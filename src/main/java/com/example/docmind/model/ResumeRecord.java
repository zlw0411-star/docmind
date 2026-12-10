package com.example.docmind.model;

/**
 * 已上传的简历记录（全文 + 元数据）。
 */
public record ResumeRecord(
        String id,
        String filename,
        String uploadedAt,
        String content,
        int chunks
) {
    public String preview(int maxLen) {
        if (content == null) {
            return "";
        }
        String compact = content.replaceAll("\\s+", " ").trim();
        return compact.length() <= maxLen ? compact : compact.substring(0, maxLen) + "...";
    }
}
