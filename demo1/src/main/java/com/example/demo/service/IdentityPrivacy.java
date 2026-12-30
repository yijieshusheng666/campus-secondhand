package com.example.demo.service;

import java.time.LocalDateTime;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import com.example.demo.entity.IdentityAuditRecord;
import com.example.demo.entity.User;
import com.example.demo.mapper.*;

@Service
public class IdentityPrivacy {
    private static final Logger log=LoggerFactory.getLogger(IdentityPrivacy.class);
    private final UserMapper users;
    private final IdentityVerificationAuditMapper audit;
    private final IdentityPrivacyEventMapper events;
    private final TransactionTemplate tx;
    private final IdentityCipher cipher;
    private final int unapprovedDays,disabledDays,auditEvidenceDays,accessLogDays;
    public IdentityPrivacy(UserMapper users,IdentityVerificationAuditMapper audit,IdentityPrivacyEventMapper events,
                           TransactionTemplate tx,IdentityCipher cipher,
                           @Value("${app.identity.retention.unapproved-days:0}")int unapprovedDays,
                           @Value("${app.identity.retention.disabled-days:0}")int disabledDays,
                           @Value("${app.identity.retention.audit-evidence-days:0}")int auditEvidenceDays,
                           @Value("${app.identity.retention.access-log-days:0}")int accessLogDays){
        this.users=users;this.audit=audit;this.events=events;this.tx=tx;this.cipher=cipher;
        this.unapprovedDays=validateDays(unapprovedDays);
        this.disabledDays=validateDays(disabledDays);
        this.auditEvidenceDays=validateDays(auditEvidenceDays);
        this.accessLogDays=validateDays(accessLogDays);
        if(!cipher.configured())log.warn("Identity data encryption unavailable; new submissions/reviews disabled until a key is configured");
    }
    private static int validateDays(int days){
        if(days<0||days>36500)throw new IllegalArgumentException("Identity retention days must be between 0 (disabled) and 36500");
        return days;
    }
    private static String nameBinding(Long userId){return "user:"+userId+":name";}
    private static String evidenceBinding(Long userId){return "user:"+userId+":review-reference";}
    private static String auditBinding(IdentityAuditRecord row){return "audit:"+row.getId()+":"+row.getUserId()+":"+row.getReviewerId()+":"+row.isApproved();}

    public String protectName(Long userId,String name){return cipher.seal(nameBinding(userId),name);}
    public String protectEvidence(Long userId,String ref){return cipher.seal(evidenceBinding(userId),ref);}

    /**
     * Called only with a locked user row; migrate exact existing contents first, with no
     * role/status change. Version 0 explicitly means plaintext even if it looks like a prefix.
     */
    public void protectLegacy(User locked){
        if(locked.getIdentityDataVersion()!=0)return;
        String name=protectName(locked.getId(),locked.getRealName());
        String evidence=protectEvidence(locked.getId(),locked.getVerificationEvidence());
        if(users.migrateIdentity(locked.getId(),name,evidence)!=1)throw new IllegalStateException("Identity data migration raced");
        locked.setRealName(name);locked.setVerificationEvidence(evidence);locked.setIdentityDataVersion(1);
    }

    /** Only an already-authorized reviewing action should call this. */
    public String readName(User user){
        if(user.getIdentityDataVersion()!=1)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"身份资料保护尚未完成");
        return cipher.open(nameBinding(user.getId()),user.getRealName());
    }

    public String maskedOwnName(User user){
        if(!Boolean.TRUE.equals(user.getVerified())||user.getIdentityDataVersion()!=1)return "";
        try{
            String name=readName(user);
            if(name==null||name.isBlank())return "";
            int count=name.codePointCount(0,name.length());
            if(count<2)return "*";
            return name.substring(0,name.offsetByCodePoints(0,1))+"*".repeat(count-1);
        }catch(ResponseStatusException unavailable){return "";}
    }
    public static String maskedStudentNumber(String stuid){
        if(stuid==null)return "";
        if(stuid.length()<=4)return "*".repeat(stuid.length());
        return stuid.substring(0,2)+"*".repeat(stuid.length()-4)+stuid.substring(stuid.length()-2);
    }

    public boolean recordDecision(User locked,boolean approved,Long reviewerId,String ref,LocalDateTime now){
        String reference=IdentityInput.evidenceReference(ref);
        if(reference==null)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,IdentityInput.REFERENCE_ERROR);
        protectLegacy(locked);
        String name=readName(locked);
        if(name==null||name.isBlank())throw new ResponseStatusException(HttpStatus.CONFLICT,"旧身份资料缺失，请重新申请核验");
        // Previously accepted malformed pending claims may still be rejected or
        // withdrawn. Never newly certify such a claim, or alter historical decisions.
        if(approved&&IdentityInput.realName(name)==null)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"当前身份申请姓名格式不符合要求，请申请人撤回后重新提交");
        String current=protectEvidence(locked.getId(),reference);
        if(users.reviewVerification(locked.getId(),approved,approved?"APPROVED":"REJECTED",
                reviewerId,current,approved?now:null)!=1)return false;
        IdentityAuditRecord row=new IdentityAuditRecord();
        row.setUserId(locked.getId());row.setReviewerId(reviewerId);row.setApproved(approved);row.setReviewedAt(now);
        // Both insert and encrypted-value write occur inside the caller's transaction.
        if(audit.appendEmpty(row)!=1||row.getId()==null)throw new IllegalStateException("Identity review audit write failed");
        String historical=cipher.seal(auditBinding(row),reference);
        if(audit.migrate(row.getId(),historical)!=1)throw new IllegalStateException("Identity review audit seal failed");
        return true;
    }

    /** Called with locked audit row (same transaction as read/migration). */
    private IdentityAuditRecord protectLegacyAudit(IdentityAuditRecord row){
        if(row.getIdentityDataVersion()!=0)return row;
        String ref=cipher.seal(auditBinding(row),row.getEvidenceReference());
        if(audit.migrate(row.getId(),ref)!=1)throw new IllegalStateException("Identity audit migration raced");
        row.setEvidenceReference(ref);row.setIdentityDataVersion(1);
        return row;
    }

    /** Bounded authorized history access only; legacy rows opportunistically sealed under lock. */
    public List<Map<String,Object>> reviewHistory(Long userId,int limit,long offset){
        List<Map<String,Object>> result=new ArrayList<>();
        for(IdentityAuditRecord entry:audit.history(userId,limit,offset)){
            // Lock even version 1 so retention cannot race a stale unredacted read.
            IdentityAuditRecord row=audit.findForUpdate(entry.getId());
            if(row==null||!userId.equals(row.getUserId()))continue;
            protectLegacyAudit(row);
            // A legacy nonconforming reference is retained encrypted under the
            // existing retention policy, but must not be sent to the browser.
            boolean redacted=row.getEvidenceRedactedAt()!=null;
            String ref=redacted||row.getEvidenceReference()==null?null:cipher.open(
                    auditBinding(row),row.getEvidenceReference());
            String safeRef=IdentityInput.evidenceReference(ref);
            Map<String,Object> view=new LinkedHashMap<>();
            view.put("id",row.getId());view.put("userId",row.getUserId());view.put("reviewerId",row.getReviewerId());
            view.put("approved",row.isApproved());view.put("evidenceReference",safeRef);
            view.put("evidenceHidden",!redacted&&ref!=null&&safeRef==null);
            view.put("reviewedAt",row.getReviewedAt());view.put("evidenceRedactedAt",row.getEvidenceRedactedAt());
            result.add(view);
        }
        return result;
    }
    public long countReviews(Long userId){return audit.countByUser(userId);}
    public boolean reviewedClaimRecently(User user,Long actor){
        LocalDateTime submitted=user.getVerificationSubmittedAt();
        if(submitted==null)return false;
        LocalDateTime recent=LocalDateTime.now().minusMinutes(30);
        LocalDateTime cutoff=submitted.isAfter(recent)?submitted:recent;
        return events.hasRecentReviewDetail(user.getId(),actor,cutoff)>0;
    }
    public void accessEvent(Long userId,Long actorId,String event){
        if(events.append(userId,actorId,event,LocalDateTime.now())!=1)
            throw new IllegalStateException("Identity privacy event audit failed");
    }

    /** Explicit self-withdrawal revokes the active claim, not the account/transaction history. */
    public void withdraw(User locked){
        if(users.withdrawIdentity(locked.getId())>0)accessEvent(locked.getId(),locked.getId(),"SELF_WITHDRAW");
    }

    /**
     * Non-destructive bounded legacy migration; all redaction policies default to disabled.
     * Compile-time defaults never invent school retention periods.
     */
    @Scheduled(initialDelay=5000,fixedDelay=60000)
    public void maintain(){
        if(!cipher.configured())return;
        for(Long id:users.findLegacyIdentityIds()){
            try{tx.executeWithoutResult(s->{User user=users.findByIdForUpdate(id);if(user!=null)protectLegacy(user);});}
            catch(RuntimeException failure){log.warn("Identity record backfill failed; preserved record for operator review");}
        }
        for(Long id:audit.findLegacyIds()){
            try{tx.executeWithoutResult(s->{IdentityAuditRecord row=audit.findForUpdate(id);if(row!=null)protectLegacyAudit(row);});}
            catch(RuntimeException failure){log.warn("Identity audit backfill failed; preserved record for operator review");}
        }
        LocalDateTime now=LocalDateTime.now();
        if(unapprovedDays>0)users.redactUnapproved(now.minusDays(unapprovedDays));
        if(disabledDays>0)users.redactDisabled(now.minusDays(disabledDays));
        if(auditEvidenceDays>0){
            // Preserve decision metadata and review history; only the sensitive reference is redacted.
            audit.redactOldEvidence(now.minusDays(auditEvidenceDays));
            users.redactOldReviewEvidence(now.minusDays(auditEvidenceDays));
        }
        if(accessLogDays>0)events.purgeOldAccessEvents(now.minusDays(accessLogDays));
    }
}
