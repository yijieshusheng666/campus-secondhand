package com.example.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.example.demo.web.UploadPaths;

@SpringBootApplication
@org.springframework.scheduling.annotation.EnableScheduling
public class Demo1Application {

    private static final Logger log = LoggerFactory.getLogger(Demo1Application.class);

    public static void main(String[] args) {
        SpringApplication.run(Demo1Application.class, args);
        // 把上传目录的绝对路径打进日志：图片 404 时不用再靠猜。
        log.info("商品图片上传目录：{}", UploadPaths.dir().getAbsolutePath());
    }

}
