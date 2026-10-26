package com.conmod.discord.service;

import com.conmod.discord.model.Message;
import com.conmod.discord.model.ModerationVerdict;
import com.conmod.discord.model.ReviewItem;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Service managing the real-time queue of messages held for moderator review.
 * Connects directly to the JavaFX Desktop Application via REST and SSE.
 */
public class ModerationQueueService {
    private final List<ReviewItem> reviewItems = new CopyOnWriteArrayList<>();
    private final Map<String, ReviewItem> itemIndex = new ConcurrentHashMap<>();

    private final AtomicInteger totalPending = new AtomicInteger(0);
    private final AtomicInteger totalApproved = new AtomicInteger(0);
    private final AtomicInteger totalRejected = new AtomicInteger(0);

    public ModerationQueueService() {}

    /**
     * Enqueues a message for human review by an admin on the JavaFX desktop app.
     */
    public ReviewItem enqueue(Message message, ModerationVerdict verdict, String channelName) {
        String reviewId = "rev-" + UUID.randomUUID().toString().substring(0, 8);
        ReviewItem item = new ReviewItem(reviewId, message, message.getChannelId(), channelName, verdict);
        reviewItems.add(0, item); // Newest items first
        itemIndex.put(reviewId, item);
        itemIndex.put(message.getId(), item);
        totalPending.incrementAndGet();
        return item;
    }

    /**
     * Retrieves review items filtered by status ("PENDING", "APPROVED", "REJECTED", or "ALL").
     */
    public List<ReviewItem> getItems(String statusFilter) {
        if (statusFilter == null || statusFilter.isEmpty() || "PENDING".equalsIgnoreCase(statusFilter)) {
            List<ReviewItem> result = new ArrayList<>();
            for (ReviewItem item : reviewItems) {
                if (item.isPending()) result.add(item);
            }
            return result;
        } else if ("ALL".equalsIgnoreCase(statusFilter)) {
            return new ArrayList<>(reviewItems);
        } else if ("RESOLVED".equalsIgnoreCase(statusFilter)) {
            List<ReviewItem> result = new ArrayList<>();
            for (ReviewItem item : reviewItems) {
                if (!item.isPending()) result.add(item);
            }
            return result;
        } else {
            List<ReviewItem> result = new ArrayList<>();
            for (ReviewItem item : reviewItems) {
                if (statusFilter.equalsIgnoreCase(item.getStatus())) result.add(item);
            }
            return result;
        }
    }

    public ReviewItem getById(String id) {
        if (id == null) return null;
        return itemIndex.get(id);
    }

    /**
     * Resolves a review item with APPROVE or REJECT action.
     */
    public ReviewItem resolve(String reviewId, String action, String moderator, String note) {
        ReviewItem item = getById(reviewId);
        if (item == null) return null;

        if ("APPROVE".equalsIgnoreCase(action)) {
            item.approve(moderator, note);
            totalPending.decrementAndGet();
            totalApproved.incrementAndGet();
        } else if ("REJECT".equalsIgnoreCase(action)) {
            item.reject(moderator, note);
            totalPending.decrementAndGet();
            totalRejected.incrementAndGet();
        }
        return item;
    }

    public int getPendingCount() {
        return Math.max(0, totalPending.get());
    }

    public int getApprovedCount() {
        return totalApproved.get();
    }

    public int getRejectedCount() {
        return totalRejected.get();
    }

    public String toJson(String statusFilter) {
        List<ReviewItem> list = getItems(statusFilter);
        StringBuilder sb = new StringBuilder("{\"count\":").append(list.size())
                .append(",\"pendingCount\":").append(getPendingCount())
                .append(",\"approvedCount\":").append(getApprovedCount())
                .append(",\"rejectedCount\":").append(getRejectedCount())
                .append(",\"items\":[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(list.get(i).toJson());
        }
        sb.append("]}");
        return sb.toString();
    }
}
