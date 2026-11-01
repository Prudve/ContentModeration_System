package com.conmod.chat.moderation;

import com.conmod.chat.model.ContentAttachment;
import com.conmod.chat.model.Message;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Domain Content Model following the Factory and Specialization patterns.
 * Provides the abstract Content base class specialized into TextContent and ImageContent.
 */
public abstract class Content {
    public enum ContentType {
        TEXT,
        IMAGE
    }

    private final String id;
    private final String author;
    private final String recipient;
    private final long timestamp;
    private final ContentType contentType;
    private final Map<String, Object> metadata;

    protected Content(String id, String author, String recipient, long timestamp, ContentType contentType, Map<String, Object> metadata) {
        this.id = id != null ? id : "cnt-" + UUID.randomUUID().toString().substring(0, 8);
        this.author = author != null ? author : "anonymous";
        this.recipient = recipient != null ? recipient : "channel-broadcast";
        this.timestamp = timestamp > 0 ? timestamp : System.currentTimeMillis();
        this.contentType = contentType;
        this.metadata = metadata != null ? new LinkedHashMap<>(metadata) : new LinkedHashMap<>();
    }

    public String getId() { return id; }
    public String getAuthor() { return author; }
    public String getRecipient() { return recipient; }
    public long getTimestamp() { return timestamp; }
    public ContentType getContentType() { return contentType; }
    public Map<String, Object> getMetadata() { return Collections.unmodifiableMap(metadata); }

    public abstract boolean hasText();
    public abstract boolean hasImage();
    public abstract String getSearchableText();

    // =========================================================================
    // Specialized: TextContent
    // =========================================================================
    public static class TextContent extends Content {
        private final String text;

        public TextContent(String id, String author, String recipient, long timestamp, String text, Map<String, Object> metadata) {
            super(id, author, recipient, timestamp, ContentType.TEXT, metadata);
            this.text = text != null ? text.trim() : "";
        }

        public String getText() { return text; }
        public int getLength() { return text.length(); }

        @Override
        public boolean hasText() { return !text.isEmpty(); }

        @Override
        public boolean hasImage() { return false; }

        @Override
        public String getSearchableText() { return text; }

        @Override
        public String toString() {
            return "TextContent[id=" + getId() + ", author=" + getAuthor() + ", length=" + text.length() + "]";
        }
    }

    // =========================================================================
    // Specialized: ImageContent
    // =========================================================================
    public static class ImageContent extends Content {
        private final String url;
        private final Path localPath;
        private final byte[] bytes;
        private final String mimeType;
        private final long fileSize;
        private final String caption;

        public ImageContent(String id, String author, String recipient, long timestamp,
                            String url, Path localPath, byte[] bytes, String mimeType,
                            long fileSize, String caption, Map<String, Object> metadata) {
            super(id, author, recipient, timestamp, ContentType.IMAGE, metadata);
            this.url = url;
            this.localPath = localPath;
            this.bytes = bytes;
            this.mimeType = mimeType != null ? mimeType : "image/jpeg";
            this.fileSize = fileSize > 0 ? fileSize : (bytes != null ? bytes.length : 0);
            this.caption = caption != null ? caption.trim() : "";
        }

        public String getUrl() { return url; }
        public Path getLocalPath() { return localPath; }
        public byte[] getBytes() { return bytes; }
        public String getMimeType() { return mimeType; }
        public long getFileSize() { return fileSize; }
        public String getCaption() { return caption; }

        @Override
        public boolean hasText() { return !caption.isEmpty(); }

        @Override
        public boolean hasImage() { return true; }

        @Override
        public String getSearchableText() { return caption; }

        @Override
        public String toString() {
            return "ImageContent[id=" + getId() + ", author=" + getAuthor() + ", size=" + fileSize + " bytes]";
        }
    }

    // =========================================================================
    // Factory Pattern: ContentFactory
    // =========================================================================
    public static class ContentFactory {
        public static TextContent createText(String author, String text) {
            return createText(null, author, null, text, null);
        }

        public static TextContent createText(String id, String author, String recipient, String text, Map<String, Object> metadata) {
            return new TextContent(id, author, recipient, System.currentTimeMillis(), text, metadata);
        }

        public static ImageContent createImage(String author, String url, Path localPath, byte[] bytes, String caption) {
            return createImage(null, author, null, url, localPath, bytes, null, caption, null);
        }

        public static ImageContent createImage(String id, String author, String recipient, String url,
                                               Path localPath, byte[] bytes, String mimeType,
                                               String caption, Map<String, Object> metadata) {
            long size = bytes != null ? bytes.length : (localPath != null ? localPath.toFile().length() : 0);
            return new ImageContent(id, author, recipient, System.currentTimeMillis(), url, localPath, bytes, mimeType, size, caption, metadata);
        }

        public static Content fromMessage(Message message, ContentAttachment attachment) {
            String authorName = message.getAuthor() != null ? message.getAuthor().getUsername() : "anonymous";
            String channelId = message.getChannelId();
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("channelId", channelId);
            meta.put("messageId", message.getId());

            if (attachment != null && attachment.isImage()) {
                return new ImageContent(
                        message.getId(),
                        authorName,
                        channelId,
                        message.getTimestamp(),
                        attachment.getUrl(),
                        null,
                        null,
                        attachment.getUrl().endsWith(".png") ? "image/png" : "image/jpeg",
                        attachment.getSizeBytes(),
                        message.getContent(),
                        meta
                );
            }
            return new TextContent(
                    message.getId(),
                    authorName,
                    channelId,
                    message.getTimestamp(),
                    message.getContent(),
                    meta
            );
        }
    }
}
