package com.example.demo.web;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import javax.imageio.ImageIO;
import org.springframework.web.multipart.MultipartFile;

/** Decode a bounded real image and normalize to clean PNG, never preserve attacker-supplied bytes. */
public final class SafeImages {
    public static final long MAX_BYTES=5L*1024*1024;
    public static final Set<String> UPLOAD_MIME_TYPES=Set.of("image/jpeg", "image/png", "image/gif");
    private static final long MAX_PIXELS=8_000_000L;
    private SafeImages(){}
    public record Stored(String name,String sha256){}
    public static Path resolve(Path root,String name) {
        if(name==null||!name.matches("[0-9a-fA-F-]{36}\\.(?i:jpg|jpeg|png|gif|webp)")) throw new IllegalArgumentException("无效图片");
        Path base=root.toAbsolutePath().normalize();
        Path file=base.resolve(name).normalize();
        if(!file.getParent().equals(base)||Files.isSymbolicLink(file)) throw new IllegalArgumentException("无效图片");
        return file;
    }
    public static Stored store(MultipartFile upload,Path root) throws IOException {
        if(upload==null||upload.isEmpty()||upload.getSize()>MAX_BYTES) throw new IllegalArgumentException("图片不能为空且单张最多5 MiB");
        String name=upload.getOriginalFilename()==null?"":upload.getOriginalFilename();
        int dot=name.lastIndexOf('.');
        String ext=dot<0?"":name.substring(dot+1).toLowerCase(Locale.ROOT);
        if(ext.equals("jpg"))ext="jpeg";
        if(!UPLOAD_MIME_TYPES.contains("image/"+ext)||!Objects.equals(upload.getContentType(),"image/"+ext))
            throw new IllegalArgumentException("图片仅支持真实 JPEG/PNG/GIF 格式");
        Files.createDirectories(root);
        Path tmp=Files.createTempFile(root,"image-",".tmp");
        String output=UUID.randomUUID()+".png";
        Path target=resolve(root,output);
        boolean moved=false;
        try {
            try(var stream=ImageIO.createImageInputStream(upload.getInputStream())){
                if(stream==null)throw new IllegalArgumentException("图片无法解码");
                var readers=ImageIO.getImageReaders(stream);
                if(!readers.hasNext())throw new IllegalArgumentException("不是有效图片");
                var reader=readers.next();
                try{
                    reader.setInput(stream,true,true);
                    if(!ext.equalsIgnoreCase(reader.getFormatName())
                        || reader.getWidth(0)<=0||reader.getHeight(0)<=0
                        ||(long)reader.getWidth(0)*reader.getHeight(0)>MAX_PIXELS)
                        throw new IllegalArgumentException("图片格式不匹配或像素过大");
                    if(!ImageIO.write(reader.read(0),"png",tmp.toFile()))throw new IllegalArgumentException("无法保存图片");
                }finally{reader.dispose();}
            }
            // Transcoding can expand compressed input. Limit output to avoid disk/response amplification.
            if(Files.size(tmp)>12L*1024*1024)throw new IllegalArgumentException("解码后的图片过大");
            String sha=hash(tmp);
            try { Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE); }
            catch(AtomicMoveNotSupportedException e){ Files.move(tmp,target); }
            moved=true;
            return new Stored(output,sha);
        } finally {
            Files.deleteIfExists(tmp);
            if(!moved)Files.deleteIfExists(target);
        }
    }
    public static String hash(Path p)throws IOException {
        try(var in=Files.newInputStream(p)){
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            byte[] buf=new byte[8192];int n;
            while((n=in.read(buf))!=-1)digest.update(buf,0,n);
            return HexFormat.of().formatHex(digest.digest());
        }catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}
    }
    public static String hashText(String text) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}
    }
    public static void delete(Path root,String name) {
        try{Files.deleteIfExists(resolve(root,name));}
        catch(IOException|IllegalArgumentException e){org.slf4j.LoggerFactory.getLogger(SafeImages.class).warn("Image rollback cleanup failed");}
    }
}
