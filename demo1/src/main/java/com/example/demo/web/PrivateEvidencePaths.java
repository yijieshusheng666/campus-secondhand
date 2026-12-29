package com.example.demo.web;

import java.nio.file.*;
import java.io.IOException;

public final class PrivateEvidencePaths {
    private PrivateEvidencePaths(){}
    public static Path dir() {
        String configured=System.getProperty("app.private-evidence.dir",
            System.getenv().getOrDefault("APP_PRIVATE_EVIDENCE_DIR",UploadPaths.dir().toPath().toAbsolutePath().resolveSibling("private-evidence").toString()));
        Path target=Paths.get(configured).toAbsolutePath().normalize();
        Path pub=UploadPaths.dir().toPath().toAbsolutePath().normalize();
        if(target.startsWith(pub)||pub.startsWith(target))
            throw new IllegalStateException("Private evidence directory must be separate from uploads");
        return target;
    }
    public static Path ensure() throws IOException {
        Path p=dir();Files.createDirectories(p);
        Path real=p.toRealPath();
        Path pub=UploadPaths.ensureDir().toPath().toRealPath();
        if(real.startsWith(pub)||pub.startsWith(real))throw new IllegalStateException("Evidence directory must be private");
        return real;
    }
}
