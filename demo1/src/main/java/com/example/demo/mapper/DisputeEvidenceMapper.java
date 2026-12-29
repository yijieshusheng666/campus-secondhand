package com.example.demo.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;
import com.example.demo.entity.DisputeEvidence;

@Mapper
public interface DisputeEvidenceMapper {
    @Insert("INSERT INTO dispute_evidence(dispute_id,author_id,kind,content,message_id,image_name,sha256,submitted_at) "
          + "VALUES(#{disputeId},#{actor},#{kind},#{content},#{messageId},#{imageName},#{sha},#{at})")
    int append(@Param("disputeId")Long disputeId,@Param("actor")Long actor,@Param("kind")String kind,
        @Param("content")String content,@Param("messageId")Long messageId,@Param("imageName")String imageName,
        @Param("sha")String sha,@Param("at")LocalDateTime at);

    @Select("SELECT id,dispute_id AS disputeId,author_id AS authorId,kind,content,message_id AS messageId,"
          + " image_name AS imageName,sha256,submitted_at AS submittedAt FROM dispute_evidence WHERE dispute_id=#{id} ORDER BY id LIMIT 100")
    List<DisputeEvidence> list(@Param("id")Long id);

    @Select("SELECT id,dispute_id AS disputeId,author_id AS authorId,kind,content,message_id AS messageId,"
          + " image_name AS imageName,sha256,submitted_at AS submittedAt FROM dispute_evidence WHERE id=#{id} AND dispute_id=#{disputeId}")
    DisputeEvidence find(@Param("disputeId")Long disputeId,@Param("id")Long id);

    @Select("SELECT COUNT(*) FROM dispute_evidence WHERE dispute_id=#{id} AND author_id=#{actor} "
          + "AND kind IN ('description','message','delivery','image')")
    int countEvidence(@Param("id")Long id,@Param("actor")Long actor);
    @Select("SELECT COUNT(*) FROM dispute_evidence WHERE dispute_id=#{id} AND kind=#{kind}")
    int countKind(@Param("id")Long id,@Param("kind")String kind);

    @Select({"<script>SELECT DISTINCT image_name FROM dispute_evidence WHERE image_name IN",
       "<foreach collection='names' item='name' open='(' separator=',' close=')'>#{name}</foreach></script>"})
    List<String> findReferencedImages(@Param("names")List<String> names);
    @Select("SELECT EXISTS(SELECT 1 FROM dispute_evidence WHERE image_name=#{name})")
    boolean existsImage(@Param("name")String name);
}
