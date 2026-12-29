package com.example.demo.controller;

import java.nio.file.*;
import java.io.IOException;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import com.example.demo.auth.AuthContext;
import com.example.demo.entity.Goods;
import com.example.demo.mapper.*;
import com.example.demo.web.*;

/** Never expose the upload directory as a static resource tree. Resolve file only after DB permission checks. */
@RestController
public class GoodsImageController {
    private final GoodsImageMapper images;
    private final GoodsMapper goods;
    private final OrderMapper orders;
    public GoodsImageController(GoodsImageMapper images,GoodsMapper goods,OrderMapper orders) {
        this.images=images;this.goods=goods;this.orders=orders;
    }
    @GetMapping("/uploads/{filename:.+}")
    public ResponseEntity<?> get(@PathVariable String filename) throws IOException {
        Path file;
        try { file=SafeImages.resolve(UploadPaths.dir().toPath(),filename); }
        catch(IllegalArgumentException e){return ResponseEntity.notFound().build();}
        String url="/uploads/"+filename;
        Long actor=AuthContext.userIdOrNull();
        boolean visible=false;
        for(Long goodsId:images.findGoodsIdsByUrl(url)) {
            Goods g=goods.findById(goodsId);
            if(g!=null&&(Goods.STATUS_ON_SALE.equals(g.getStatus())||AuthContext.isAdmin()||java.util.Objects.equals(actor,g.getUserId()))) {
                visible=true;break;
            }
        }
        if(!visible&&actor!=null)visible=orders.existsOrderImageForActor(url,actor)||(AuthContext.isAdmin()&&orders.existsOrderImage(url));
        if(!visible||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>12*1024*1024L)
            return ResponseEntity.notFound().build();
        // Check actual format on old files too; never return user-supplied media type or HTML.
        String mime;
        try(var stream=javax.imageio.ImageIO.createImageInputStream(file.toFile())) {
            if(stream==null)return ResponseEntity.notFound().build();
            var readers=javax.imageio.ImageIO.getImageReaders(stream);
            if(!readers.hasNext())return ResponseEntity.notFound().build();
            var reader=readers.next();
            try {
                reader.setInput(stream,true,true);
                String fmt=reader.getFormatName().toLowerCase(java.util.Locale.ROOT);
                if((long)reader.getWidth(0)*reader.getHeight(0)>8_000_000L || !java.util.Set.of("jpeg","png","gif").contains(fmt))
                    return ResponseEntity.notFound().build();
                mime="image/"+fmt;
            }finally{reader.dispose();}
        }catch(IOException e){return ResponseEntity.notFound().build();}
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .contentType(MediaType.parseMediaType(mime)).body(new FileSystemResource(file));
    }
}
