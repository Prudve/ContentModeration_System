package com.conmod.discord.model;

/**
 * Represents an uploaded media attachment (e.g. image).
 */
public class ContentAttachment {
    private final String id;
    private final String fileName;
    private final String url;
    private final String contentType;
    private final long sizeBytes;

    public ContentAttachment(String id, String fileName, String url, String contentType, long sizeBytes) {
        this.id = id;
        this.fileName = fileName;
        this.url = url;
        this.contentType = contentType != null ? contentType : "image/jpeg";
        this.sizeBytes = sizeBytes;
    }

    public String getId() {
        return id;
    }

    public String getFileName() {
        return fileName;
    }

    public String getUrl() {
        return url;
    }

    public String getContentType() {
        return contentType;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public boolean isImage() {
        return contentType != null && contentType.startsWith("image/");
    }

    public String toJson() {
        return "{" +
                "\"id\":\"" + escape(id) + "\"," +
                "\"fileName\":\"" + escape(fileName) + "\"," +
                "\"url\":\"" + escape(url) + "\"," +
                "\"contentType\":\"" + escape(contentType) + "\"," +
                "\"sizeBytes\":" + sizeBytes + "," +
                "\"isImage\":" + isImage() +
                "}";
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }
}
