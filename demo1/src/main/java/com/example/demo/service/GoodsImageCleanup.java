package com.example.demo.service;

import java.nio.file.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import com.example.demo.mapper.*;
import com.example.demo.web.UploadPaths;

/** Reclaim only generated and old unreferenced files; batch DB lookups to avoid N+1 scans. */
@Component
public class GoodsImageCleanup {
    private final GoodsImageMapper images; private final OrderMapper orders;
    public GoodsImageCleanup(GoodsImageMapper images,OrderMapper orders){this.images=images;this.orders=orders;}
    @Scheduled(fixedDelay=86400000,initialDelay=120000)
    public void clean(){
        Path root=UploadPaths.dir().toPath();
        if(!Files.isDirectory(root))return;
        Instant cutoff=Instant.now().minus(1,ChronoUnit.DAYS);
        try(var files=Files.newDirectoryStream(root)){
            List<Path> batch=new ArrayList<>(100);
            for(Path f:files){
                String name=f.getFileName().toString();
                if(!Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS))continue;
                if(Files.getLastModifiedTime(f,LinkOption.NOFOLLOW_LINKS).toInstant().isAfter(cutoff))continue;
                if(name.matches("image-[0-9]+\\.tmp")){Files.deleteIfExists(f);continue;}
                if(!name.matches("[0-9a-fA-F-]{36}\\.(?i:jpg|jpeg|png|gif|webp)"))continue;
                batch.add(f);
                if(batch.size()==100){deleteUnreferenced(batch);batch.clear();}
            }
            if(!batch.isEmpty())deleteUnreferenced(batch);
        }catch(Exception e){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Orphan image cleanup deferred");}
    }
    private void deleteUnreferenced(List<Path> batch)throws java.io.IOException{
        List<String> urls=batch.stream().map(f->"/uploads/"+f.getFileName()).toList();
        Set<String> references=new HashSet<>(images.findReferencedUrls(urls));
        references.addAll(orders.findReferencedOrderImageUrls(urls));
        for(Path f:batch)if(!references.contains("/uploads/"+f.getFileName())&&Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(f);
    }
}
