package com.example.demo.entity;

import java.time.LocalDateTime;

/** Append-only evidence; imageName is internal and never directly exposed. */
public record DisputeEvidence(Long id,Long disputeId,Long authorId,String kind,String content,
    Long messageId,String imageName,String sha256,LocalDateTime submittedAt) {}
