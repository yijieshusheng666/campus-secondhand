package com.example.demo.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.LocalDateTime;

/** Persistence record; never return directly from controllers. */
public class IdentityAuditRecord {
    private Long id,userId,reviewerId;
    private boolean approved;
    @JsonIgnore private String evidenceReference;
    @JsonIgnore private int identityDataVersion;
    private LocalDateTime reviewedAt,evidenceRedactedAt;
    public Long getId(){return id;} public void setId(Long v){id=v;}
    public Long getUserId(){return userId;} public void setUserId(Long v){userId=v;}
    public Long getReviewerId(){return reviewerId;} public void setReviewerId(Long v){reviewerId=v;}
    public boolean isApproved(){return approved;} public void setApproved(boolean v){approved=v;}
    public String getEvidenceReference(){return evidenceReference;} public void setEvidenceReference(String v){evidenceReference=v;}
    public int getIdentityDataVersion(){return identityDataVersion;} public void setIdentityDataVersion(int v){identityDataVersion=v;}
    public LocalDateTime getReviewedAt(){return reviewedAt;} public void setReviewedAt(LocalDateTime v){reviewedAt=v;}
    public LocalDateTime getEvidenceRedactedAt(){return evidenceRedactedAt;} public void setEvidenceRedactedAt(LocalDateTime v){evidenceRedactedAt=v;}
}
