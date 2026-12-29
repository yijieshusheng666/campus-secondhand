package com.example.demo.service;

import java.nio.file.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import com.example.demo.mapper.DisputeEvidenceMapper;
import com.example.demo.web.PrivateEvidencePaths;

/** Only reclaim unreferenced generated files after a grace period; preserve submitted evidence. */
@Component
public class PrivateEvidenceCleanup {
    private final DisputeEvidenceMapper evidence;
    public PrivateEvidenceCleanup(DisputeEvidenceMapper evidence){this.evidence=evidence;}
    @Scheduled(fixedDelay=86400000,initialDelay=180000)
    public void clean(){
        Path root=PrivateEvidencePaths.dir();
        if(!Files.isDirectory(root))return;
        Instant cutoff=Instant.now().minus(1,ChronoUnit.DAYS);
        try(var files=Files.newDirectoryStream(root)){
            List<Path> batch=new ArrayList<>(100);
            for(Path f:files){
                String name=f.getFileName().toString();
                if(!Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS))continue;
                if(Files.getLastModifiedTime(f,LinkOption.NOFOLLOW_LINKS).toInstant().isAfter(cutoff))continue;
                if(name.matches("image-[0-9]+\\.tmp")){Files.deleteIfExists(f);continue;}
                if(!name.matches("[0-9a-fA-F-]{36}\\.png"))continue;
                batch.add(f);
                if(batch.size()==100){deleteUnreferenced(batch);batch.clear();}
            }
            if(!batch.isEmpty())deleteUnreferenced(batch);
        }catch(Exception e){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Private evidence cleanup deferred");}
    }
    private void deleteUnreferenced(List<Path> batch)throws java.io.IOException{
        List<String> names=batch.stream().map(f->f.getFileName().toString()).toList();
        Set<String> refs=new HashSet<>(evidence.findReferencedImages(names));
        for(Path f:batch)if(!refs.contains(f.getFileName().toString())&&Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(f);
    }
}
