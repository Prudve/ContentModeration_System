/**
 * ConMod Real-Time Chat Platform - Client Application Logic
 * Integrates with Java OOP Backend, SSE Real-Time Stream, and Multi-Tier Moderation
 */

// Application State
const state = {
    guild: null,
    activeChannelId: 'ch-general',
    activeContext: 'standard',
    currentUser: {
        id: 'user-' + Math.floor(Math.random() * 89999 + 10000),
        username: 'CyberPilot',
        tag: '1337',
        avatarColor: '#5865F2'
    },
    attachedImage: null, // { id, fileName, url, contentType, sizeBytes }
    eventSource: null,
    members: []
};

// Context Definition Matrix
const CONTEXT_THRESHOLDS = {
    academic: {
        name: 'Academic (Strict)',
        badge: '🎓 Academic',
        tag: 'Strict',
        description: 'Zero tolerance for toxicity, insults, or harassment. Strict review.',
        matrix: [
            { category: 'Toxic', accept: 'Below 0.35', review: '0.35 to below 0.85', reject: '0.85 and above' },
            { category: 'Threat', accept: 'Below 0.30', review: '0.30 to below 0.80', reject: '0.80 and above' },
            { category: 'Insult', accept: 'Below 0.30', review: '0.30 to below 0.80', reject: '0.80 and above' },
            { category: 'Identity hate', accept: 'Below 0.30', review: '0.30 to below 0.80', reject: '0.80 and above' }
        ]
    },
    standard: {
        name: 'Standard (Balanced)',
        badge: '🛡️ Standard',
        tag: 'Balanced',
        description: 'Calibrated community baseline balancing expression with protection against severe harms.',
        matrix: [
            { category: 'Toxic', accept: 'Below 0.50', review: '0.50 to below 0.99', reject: '0.99 and above' },
            { category: 'Threat', accept: 'Below 0.50', review: '0.50 to below 0.950', reject: '0.950 and above' },
            { category: 'Insult', accept: 'Below 0.50', review: '0.50 to below 0.944', reject: '0.944 and above' },
            { category: 'Identity hate', accept: 'Below 0.50', review: '0.50 to below 0.950', reject: '0.950 and above' }
        ]
    },
    friendly: {
        name: 'Friendly (Relaxed)',
        badge: '☕ Friendly',
        tag: 'Relaxed',
        description: 'Relaxed thresholds allowing casual banter and gaming slang while firmly blocking severe harms.',
        matrix: [
            { category: 'Toxic', accept: 'Casual banter & below 0.985', review: '0.985 to below 0.999', reject: '0.999 and above' },
            { category: 'Threat', accept: 'Below 0.75', review: '0.75 to below 0.985', reject: '0.985 and above' },
            { category: 'Insult', accept: 'Below 0.975', review: '0.975 to below 0.990', reject: '0.990 and above' },
            { category: 'Identity hate', accept: 'Below 0.70', review: '0.70 to below 0.975', reject: '0.975 and above' }
        ]
    }
};

// DOM Elements
const el = {
    channelsList: document.getElementById('channelsList'),
    messagesScroller: document.getElementById('messagesScroller'),
    activeChannelTitle: document.getElementById('activeChannelTitle'),
    activeChannelTopic: document.getElementById('activeChannelTopic'),
    messageInput: document.getElementById('messageInput'),
    sendBtn: document.getElementById('sendBtn'),
    fileInput: document.getElementById('fileInput'),
    attachmentPreview: document.getElementById('attachmentPreview'),
    previewThumb: document.getElementById('previewThumb'),
    previewName: document.getElementById('previewName'),
    removeAttachmentBtn: document.getElementById('removeAttachmentBtn'),
    membersList: document.getElementById('membersList'),
    currentUsername: document.getElementById('currentUsername'),
    currentUserTag: document.getElementById('currentUserTag'),
    currentUserAvatar: document.getElementById('currentUserAvatar'),
    policyModal: document.getElementById('policyModal'),
    openPolicyBtn: document.getElementById('openPolicyBtn'),
    openPolicyBtn2: document.getElementById('openPolicyBtn2'),
    closePolicyBtn: document.getElementById('closePolicyBtn'),
    toastContainer: document.getElementById('toastContainer'),
    profileModal: document.getElementById('profileModal'),
    closeProfileBtn: document.getElementById('closeProfileBtn'),
    saveProfileBtn: document.getElementById('saveProfileBtn'),
    nicknameInput: document.getElementById('nicknameInput'),
    avatarColorSelect: document.getElementById('avatarColorSelect')
};

// Initialize Application
document.addEventListener('DOMContentLoaded', () => {
    loadUserFromStorage();
    fetchGuildData();
    fetchActiveContext();
    initSSE();
    setupEventListeners();
    setupDragAndDrop();
});

// Load user nickname from localStorage if available
function loadUserFromStorage() {
    const saved = localStorage.getItem('conmod_chat_user');
    if (saved) {
        try {
            state.currentUser = JSON.parse(saved);
        } catch (e) {}
    }
    renderCurrentUser();
}

function renderCurrentUser() {
    el.currentUsername.textContent = state.currentUser.username;
    el.currentUserTag.textContent = '#' + state.currentUser.tag;
    el.currentUserAvatar.style.backgroundColor = state.currentUser.avatarColor;
    el.currentUserAvatar.textContent = state.currentUser.username.charAt(0).toUpperCase();
}

// 1. Fetch Guild and Channels
async function fetchGuildData() {
    try {
        const res = await fetch('/api/guild');
        const data = await res.json();
        state.guild = data;
        state.members = data.members || [];

        renderChannels(data.channels || []);
        renderMembers(state.members);

        // Load default channel messages
        switchChannel(state.activeChannelId);
    } catch (err) {
        console.error('Failed to fetch guild data:', err);
        showToast('Connecting to Java platform...', 'flagged');
    }
}

// 2. Render Channels Sidebar
function renderChannels(channels) {
    el.channelsList.innerHTML = '';
    channels.forEach(ch => {
        const btn = document.createElement('a');
        btn.className = `channel-btn ${ch.id === state.activeChannelId ? 'active' : ''}`;
        btn.href = `#${ch.name}`;
        btn.dataset.channelId = ch.id;
        btn.onclick = (e) => {
            e.preventDefault();
            switchChannel(ch.id);
        };

        const isLogs = ch.type === 'AUDIT_LOGS';
        const icon = isLogs ? '🛡️' : '#';

        btn.innerHTML = `
            <div class="channel-btn-content">
                <span class="channel-hash">${icon}</span>
                <span class="channel-name">${escapeHtml(ch.name)}</span>
            </div>
            ${isLogs ? '<span class="channel-unread-pill alert">LOGS</span>' : ''}
        `;
        el.channelsList.appendChild(btn);
    });
}

// 3. Switch Channel
async function switchChannel(channelId) {
    state.activeChannelId = channelId;

    // Update active style in channel list using dataset.channelId
    document.querySelectorAll('.channel-btn').forEach(btn => {
        btn.classList.toggle('active', btn.dataset.channelId === channelId);
    });

    const channel = state.guild?.channels?.find(c => c.id === channelId);
    if (channel) {
        el.activeChannelTitle.textContent = channel.name;
        el.activeChannelTopic.textContent = channel.topic;

        // Handle read-only audit logs channel
        if (channel.type === 'AUDIT_LOGS') {
            el.messageInput.disabled = true;
            el.messageInput.placeholder = '🛡️ Input locked — Read-only moderation audit channel';
            el.sendBtn.disabled = true;
        } else {
            el.messageInput.disabled = false;
            el.messageInput.placeholder = `Message #${channel.name}`;
            el.sendBtn.disabled = false;
        }
    }

    // Load messages
    try {
        const res = await fetch(`/api/channels/messages?channelId=${encodeURIComponent(channelId)}`);
        const data = await res.json();
        renderMessages(data.messages || [], channel);
    } catch (err) {
        console.error('Failed to load messages for channel:', err);
    }
}

// 4. Render Messages
function renderMessages(messages, channel) {
    el.messagesScroller.innerHTML = '';

    // Channel welcome banner
    const banner = document.createElement('div');
    banner.className = 'channel-welcome-banner';
    const isLogs = channel?.type === 'AUDIT_LOGS';
    banner.innerHTML = `
        <div class="channel-welcome-icon">${isLogs ? '🛡️' : '#'}</div>
        <div class="channel-welcome-title">Welcome to #${escapeHtml(channel?.name || 'chat')}!</div>
        <div class="channel-welcome-desc">
            ${isLogs ? 'This is the start of the AutoMod Audit channel. Real-time dropped violations and moderator flags are logged here.' : escapeHtml(channel?.topic || 'This is the start of the channel.')}
        </div>
    `;
    el.messagesScroller.appendChild(banner);

    messages.forEach(msg => {
        appendMessageCard(msg, false);
    });

    scrollToBottom();
}

// 5. Append Single Message Card
function appendMessageCard(msg, shouldScroll = true) {
    const card = document.createElement('div');
    card.className = `message-card ${msg.isSystem ? 'system' : ''}`;
    card.dataset.msgId = msg.id;
    // [ChatApp] author id lets the messaging add-on decide whether to show "Report".
    card.dataset.authorId = (msg.author && msg.author.id) || '';

    const author = msg.author || { username: 'Anonymous', avatarColor: '#5865F2' };
    const firstLetter = author.username.charAt(0).toUpperCase();

    // Check moderation badges
    let modBadgeHtml = '';
    let detailsHtml = '';

    if (msg.verdict) {
        if (msg.verdict.isAccept) {
            modBadgeHtml = `<span class="mod-badge-clean" title="Clean (All categories < 0.50)">✓ Clean</span>`;
        } else if (msg.verdict.isReview) {
            // [ChatApp] Users never see model scores; staff see them in the staff console.
            modBadgeHtml = `<span class="mod-badge-flagged" title="Checked by a moderator">⚠️ Moderator Reviewed</span>`;
            detailsHtml = `<div class="mod-badge-details">⚠️ <strong>Approved after moderator review.</strong></div>`;
        }
    }

    // Check attachment
    let attachmentHtml = '';
    if (msg.attachment && msg.attachment.url) {
        attachmentHtml = `
            <div class="message-attachment-container">
                <img src="${escapeHtml(msg.attachment.url)}" class="message-attachment-img" alt="Attachment" onclick="openLightbox('${escapeHtml(msg.attachment.url)}')"/>
                <div class="attachment-badge">Image attachment</div>
            </div>
        `;
    }

    card.innerHTML = `
        <div class="message-avatar" style="background-color: ${escapeHtml(author.avatarColor || '#5865F2')}">
            ${firstLetter}
        </div>
        <div class="message-content-wrapper">
            <div class="message-header">
                <span class="message-author">${escapeHtml(author.username)}</span>
                ${author.isBot ? '<span class="bot-tag">BOT</span>' : (author.role === 'Moderator' ? '<span class="bot-tag" style="background-color:#23a55a">MOD</span>' : '')}
                <span class="message-timestamp">${escapeHtml(msg.formattedTime || 'Just now')}</span>
                ${modBadgeHtml}
            </div>
            <div class="message-body">${formatMessageText(msg.content)}</div>
            ${detailsHtml}
            ${attachmentHtml}
        </div>
    `;

    el.messagesScroller.appendChild(card);

    // [ChatApp] Adds the Report button (U5) when the messaging add-on is loaded.
    if (window.ChatFeatures) {
        window.ChatFeatures.decorateCard(card, msg);
    }

    if (shouldScroll) {
        scrollToBottom();
    }
}

// Append Clyde-Style AutoMod Blocked Incident Alert (Only visible to sender)
function appendBlockedIncidentAlert(alertText, details, confidence, tier) {
    const card = document.createElement('div');
    card.className = 'automod-block-card';
    const confHtml = (confidence !== undefined && confidence !== null) 
        ? `<span class="automod-pill confidence-pill">Confidence: ${Math.round(confidence * 1000) / 10}%</span>` : '';
    const tierHtml = tier ? `<span class="automod-pill tier-pill">${escapeHtml(tier)}</span>` : '';
    card.innerHTML = `
        <div class="automod-icon">🛑</div>
        <div class="automod-content">
            <div class="automod-block-header">
                <span>ConMod AutoMod • Only you can see this</span>
                ${tierHtml}
                ${confHtml}
            </div>
            <div class="automod-block-desc">
                Your message was <strong>dropped and not posted</strong> because it exceeded the community guideline threshold:
            </div>
            <div class="automod-block-reason">${escapeHtml(details || alertText)}</div>
        </div>
    `;
    el.messagesScroller.appendChild(card);
    scrollToBottom();
}

// Append Clyde-Style AutoMod Review Queue Incident Alert
function appendReviewIncidentAlert(alertText, details, confidence, tier) {
    const card = document.createElement('div');
    card.className = 'automod-review-card';
    const confHtml = (confidence !== undefined && confidence !== null) 
        ? `<span class="automod-pill confidence-pill">Confidence: ${Math.round(confidence * 1000) / 10}%</span>` : '';
    const tierHtml = tier ? `<span class="automod-pill tier-pill">${escapeHtml(tier)}</span>` : '';
    card.innerHTML = `
        <div class="automod-icon">⏳</div>
        <div class="automod-content">
            <div class="automod-review-header">
                <span>ConMod AutoMod • Held for Moderator Review</span>
                ${tierHtml}
                ${confHtml}
            </div>
            <div class="automod-block-desc">
                Your message was flagged and <strong>routed to the Administrator Desktop Application review queue</strong>:
            </div>
            <div class="automod-review-reason">${escapeHtml(details || alertText)}</div>
        </div>
    `;
    el.messagesScroller.appendChild(card);
    scrollToBottom();
}

// 6. Send Message with Moderation Check
async function sendMessage() {
    const text = el.messageInput.value.trim();
    const attachment = state.attachedImage;

    if (!text && !attachment) {
        showToast('Please enter a message or attach an image.', 'flagged');
        return;
    }

    // [ChatApp] Client-side length check mirrors the server rule (2000 characters).
    if (text.length > 2000) {
        showToast(`Messages can be at most 2000 characters (yours has ${text.length}).`, 'flagged');
        return;
    }

    // Clear input and thumbnail preview immediately for responsiveness
    el.messageInput.value = '';
    clearAttachment();

    const payload = {
        channelId: state.activeChannelId,
        content: text,
        username: state.currentUser.username,   // ignored by the server when signed in
        avatarColor: state.currentUser.avatarColor,
        attachmentId: attachment ? attachment.id : null, // [ChatApp] server re-validates ownership
        attachment: attachment
    };

    try {
        const res = await fetch('/api/channels/messages', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload)
        });

        const result = await res.json();
        console.log('Post Moderation Result:', result);

        // [ChatApp] Validation, mute / rate-limit and session errors are not moderation blocks.
        if (!res.ok) {
            if (res.status === 401) { location.href = '/login.html'; return; }
            el.messageInput.value = text; // give the text back so nothing is lost
            showToast(result.message || 'The message could not be sent.', res.status === 429 ? 'blocked' : 'flagged');
            if (res.status === 429 && window.ChatFeatures) window.ChatFeatures.refreshNotices();
            return;
        }

        if (!result.success) {
            // Message BLOCKED by moderation policy!
            // Do NOT post message to the channel!
            const details = result.verdict?.violationDetails || result.alertMessage;
            appendBlockedIncidentAlert(result.alertMessage, details, result.verdict?.confidence, result.verdict?.tier);
            showToast('🛑 Message blocked by ConMod AutoMod', 'blocked');
        } else if (result.reviewPending) {
            // Message HELD FOR MODERATOR REVIEW!
            const details = result.verdict?.violationDetails || result.alertMessage;
            appendReviewIncidentAlert(result.alertMessage, details, result.verdict?.confidence, result.verdict?.tier);
            showToast('⏳ Sent to Administrator Desktop Review Queue', 'flagged');
            const pendingMsg = result.message || result.postedMessage;
            if (window.ConModSupabase && pendingMsg) {
                window.ConModSupabase.persistMessage(pendingMsg, state.activeChannelId, 'PENDING_REVIEW');
                window.ConModSupabase.persistReview(result, pendingMsg);
            }
        } else {
            // Message ALLOWED cleanly
            showToast('✓ Message posted cleanly', 'clean');
            const cleanMsg = result.message || result.postedMessage;
            if (window.ConModSupabase && cleanMsg) {
                window.ConModSupabase.persistMessage(cleanMsg, state.activeChannelId, 'DELIVERED');
            }
        }
    } catch (err) {
        console.error('Error posting message:', err);
        showToast('Network error while moderating message.', 'blocked');
    }
}

// 7. Image Uploading
async function handleImageFile(file) {
    // [ChatApp] F2: PNG/JPG only, max 5 MB (the server re-checks the actual file content).
    if (!file || !['image/png', 'image/jpeg'].includes(file.type)) {
        showToast('Only PNG and JPG images can be sent.', 'flagged');
        el.fileInput.value = '';
        return;
    }
    if (file.size > 5 * 1024 * 1024) {
        showToast('Images must be 5 MB or smaller.', 'flagged');
        el.fileInput.value = '';
        return;
    }

    showToast('Uploading image attachment...', 'clean');

    // Local thumbnail preview immediately
    const reader = new FileReader();
    reader.onload = (e) => {
        el.previewThumb.src = e.target.result;
        el.previewName.textContent = file.name;
        el.attachmentPreview.classList.add('active');
    };
    reader.readAsDataURL(file);

    // Upload to Java backend
    const formData = new FormData();
    formData.append('file', file);

    try {
        const res = await fetch('/api/upload', {
            method: 'POST',
            body: formData
        });
        const attachment = await res.json();
        if (!res.ok) {
            if (res.status === 401) { location.href = '/login.html'; return; }
            throw new Error(attachment.message || 'Upload rejected');
        }

        // Store attachment into Supabase Storage bucket ('chat-images')
        if (window.ConModSupabase && window.ConModSupabase.isConfigured()) {
            try {
                const sbData = await window.ConModSupabase.uploadImageAttachment(file);
                if (sbData && sbData.url) {
                    attachment.url = sbData.url;
                    attachment.supabaseUrl = sbData.url;
                    console.log('[Supabase Storage] Image stored in bucket:', sbData.url);
                }
            } catch (sbErr) {
                console.warn('[Supabase Storage] Upload note (local fallback active):', sbErr);
            }
        }

        state.attachedImage = attachment;
        showToast('Image attached and ready to post! (Subject to image & OCR moderation)', 'clean');
    } catch (err) {
        console.error('Image upload failed:', err);
        showToast(err.message && err.message !== 'Failed to fetch' ? err.message : 'Image upload failed.', 'blocked');
        clearAttachment();
    }
}

// [ChatApp] U2 A1: the user removes a pending upload before sending; the server deletes it.
function cancelAttachment() {
    const att = state.attachedImage;
    clearAttachment();
    if (att && att.id) {
        fetch('/api/chat/upload/cancel', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ id: att.id })
        }).catch(() => {});
    }
}

function clearAttachment() {
    state.attachedImage = null;
    el.attachmentPreview.classList.remove('active');
    el.previewThumb.src = '';
    el.fileInput.value = '';
}

// 8. Server-Sent Events (SSE) for Real-Time Sync
function initSSE() {
    if (state.eventSource) {
        state.eventSource.close();
    }

    state.eventSource = new EventSource('/api/events');

    state.eventSource.addEventListener('message_created', (event) => {
        try {
            const msg = JSON.parse(event.data);
            // Append if message belongs to active channel
            if (msg.channelId === state.activeChannelId) {
                // [ChatApp] ignore a duplicate of a card that is already shown
                if (document.querySelector(`.message-card[data-msg-id="${CSS.escape(msg.id)}"]`)) return;
                appendMessageCard(msg, true);
            } else if (msg.channelId === 'ch-logs') {
                // Flash alert on audit logs channel if user is on another channel
                const logsBtn = document.querySelector('a[href="#🛡️-moderation-logs"] .channel-unread-pill');
                if (logsBtn) {
                    logsBtn.style.animation = 'pulse 1s 3';
                }
            }
        } catch (e) {
            console.error('Failed to parse incoming SSE message:', e);
        }
    });

    state.eventSource.addEventListener('review_queued', (event) => {
        try {
            const item = JSON.parse(event.data);
            showToast(`⚠️ [Review Queue] Message in #${item.channelName} sent to admin desktop app`, 'flagged');
        } catch (e) {}
    });

    state.eventSource.addEventListener('review_resolved', (event) => {
        try {
            const item = JSON.parse(event.data);
            if (item.status === 'APPROVED') {
                showToast(`✅ [Moderator Action] Message from @${item.message?.author?.username || 'user'} APPROVED`, 'clean');
            } else if (item.status === 'REJECTED') {
                showToast(`🛑 [Moderator Action] Message from @${item.message?.author?.username || 'user'} REJECTED`, 'blocked');
            }
        } catch (e) {}
    });

    // [ChatApp] U4/U11: final decisions applied to the messaging view in real time.
    state.eventSource.addEventListener('message_removed', (event) => {
        try {
            const data = JSON.parse(event.data);
            if (window.ChatFeatures) window.ChatFeatures.onMessageRemoved(data);
        } catch (e) {}
    });

    state.eventSource.addEventListener('message_restored', (event) => {
        try {
            const msg = JSON.parse(event.data);
            if (window.ChatFeatures) window.ChatFeatures.onMessageRestored(msg);
        } catch (e) {}
    });

    state.eventSource.addEventListener('notifications_changed', (event) => {
        try {
            const data = JSON.parse(event.data);
            if (window.ChatFeatures) window.ChatFeatures.onNotificationsChanged(data);
        } catch (e) {}
    });

    state.eventSource.addEventListener('context_updated', (event) => {
        try {
            const data = JSON.parse(event.data);
            if (data.activeContext && data.activeContext !== state.activeContext) {
                applyContextToUI(data.activeContext, false);
                const info = CONTEXT_THRESHOLDS[data.activeContext] || {};
                showToast(`Moderation Mode updated to ${info.badge || data.activeContext}`, 'clean');
            }
        } catch (e) {}
    });

    state.eventSource.onerror = () => {
        // Retry in 3 seconds if disconnected
        // [ChatApp] close first so the browser does not keep a second connection retrying
        state.eventSource.close();
        setTimeout(initSSE, 3000);
    };
}

// 9. Members Sidebar Rendering
function renderMembers(members) {
    el.membersList.innerHTML = '';

    const bots = members.filter(m => m.isBot);
    const mods = members.filter(m => !m.isBot && m.role === 'Moderator');
    
    // Ensure current user is included in members
    let allOnline = members.filter(m => !m.isBot && m.role !== 'Moderator');
    const hasCurrent = allOnline.some(m => m.username === state.currentUser.username);
    if (!hasCurrent) {
        allOnline = [{
            id: state.currentUser.id,
            username: state.currentUser.username,
            avatarColor: state.currentUser.avatarColor,
            status: 'online',
            isBot: false,
            role: 'Member'
        }, ...allOnline];
    } else {
        allOnline = allOnline.map(m => m.username === state.currentUser.username 
            ? { ...m, avatarColor: state.currentUser.avatarColor } 
            : m);
    }

    appendMemberSection(`AUTOMOD AI — ${bots.length}`, bots);
    appendMemberSection(`MODERATORS — ${mods.length}`, mods);
    appendMemberSection(`MEMBERS — ${allOnline.length}`, allOnline);
}

function appendMemberSection(title, list) {
    if (list.length === 0) return;

    const group = document.createElement('div');
    group.className = 'member-group';
    group.innerHTML = `<div class="member-group-title">${escapeHtml(title)}</div>`;

    list.forEach(m => {
        const row = document.createElement('div');
        row.className = 'member-row';
        const initial = m.username.charAt(0).toUpperCase();
        const statusColor = m.status === 'dnd' ? '#f23f43' : (m.status === 'idle' ? '#f0b232' : '#23a55a');

        row.innerHTML = `
            <div class="member-avatar" style="background-color: ${escapeHtml(m.avatarColor || '#5865F2')}">
                ${initial}
                <div class="member-status-dot" style="background-color: ${statusColor}"></div>
            </div>
            <div class="member-name-block">
                <span class="member-username">
                    ${escapeHtml(m.username)}
                    ${m.isBot ? '<span class="bot-tag">BOT</span>' : (m.role === 'Moderator' ? '<span class="bot-tag" style="background-color:#23a55a">MOD</span>' : '')}
                </span>
            </div>
        `;
        group.appendChild(row);
    });

    el.membersList.appendChild(group);
}

// 10. Event Listeners Setup
function setupEventListeners() {
    // Send message on Enter key (without Shift)
    el.messageInput.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && !e.shiftKey) {
            e.preventDefault();
            sendMessage();
        }
    });

    el.sendBtn.addEventListener('click', sendMessage);

    // File input trigger
    el.fileInput.addEventListener('change', (e) => {
        if (e.target.files && e.target.files[0]) {
            handleImageFile(e.target.files[0]);
        }
    });

    el.removeAttachmentBtn.addEventListener('click', cancelAttachment);

    // Context Switcher Buttons (Top Header)
    document.querySelectorAll('.context-btn').forEach(btn => {
        btn.addEventListener('click', () => {
            const targetCtx = btn.dataset.context;
            if (targetCtx && targetCtx !== state.activeContext) {
                setModerationContext(targetCtx);
            }
        });
    });

    // Policy Modal
    const openPolicy = () => {
        applyContextToUI(state.activeContext, true);
        el.policyModal.classList.add('active');
    };

    if (el.openPolicyBtn) el.openPolicyBtn.addEventListener('click', openPolicy);
    if (el.openPolicyBtn2) el.openPolicyBtn2.addEventListener('click', openPolicy);

    if (el.closePolicyBtn) {
        el.closePolicyBtn.addEventListener('click', () => {
            el.policyModal.classList.remove('active');
        });
    }

    el.policyModal.addEventListener('click', (e) => {
        if (e.target === el.policyModal) {
            el.policyModal.classList.remove('active');
        }
    });

    // Modal Context Tabs
    document.querySelectorAll('.modal-tab-btn').forEach(btn => {
        btn.addEventListener('click', () => {
            const rawTab = btn.dataset.tab || btn.dataset.ctx;
            const targetTab = rawTab === 'normal' ? 'standard' : rawTab;
            if (targetTab) {
                document.querySelectorAll('.modal-tab-btn').forEach(b => {
                    const bTab = b.dataset.tab || b.dataset.ctx;
                    b.classList.toggle('active', b === btn || bTab === targetTab || (targetTab === 'standard' && bTab === 'normal'));
                });
                renderThresholdTable(targetTab);
            }
        });
    });

    // Profile Customization Modal (Change Nickname & Color)
    const profileBox = document.getElementById('userProfileBox');
    if (profileBox) {
        profileBox.addEventListener('click', () => {
            el.nicknameInput.value = state.currentUser.username;
            el.avatarColorSelect.value = state.currentUser.avatarColor;
            el.profileModal.classList.add('active');
        });
    }

    if (el.closeProfileBtn) {
        el.closeProfileBtn.addEventListener('click', () => {
            el.profileModal.classList.remove('active');
        });
    }

    if (el.saveProfileBtn) {
        el.saveProfileBtn.addEventListener('click', () => {
            const newNick = el.nicknameInput.value.trim();
            if (newNick) {
                state.currentUser.username = newNick;
                state.currentUser.avatarColor = el.avatarColorSelect.value;
                localStorage.setItem('conmod_chat_user', JSON.stringify(state.currentUser));
                renderCurrentUser();
                renderMembers(state.members);
                showToast('Profile updated!', 'clean');
            }
            el.profileModal.classList.remove('active');
        });
    }
}

// Moderation Context Management
async function fetchActiveContext() {
    try {
        const res = await fetch('/api/moderation/context');
        if (res.ok) {
            const data = await res.json();
            if (data.activeContext) {
                applyContextToUI(data.activeContext, true);
            }
        }
    } catch (e) {
        console.warn('Could not fetch active moderation context:', e);
        renderThresholdTable(state.activeContext);
    }
}

async function setModerationContext(targetCtx) {
    applyContextToUI(targetCtx, true);
    try {
        const res = await fetch('/api/moderation/context', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ context: targetCtx })
        });
        if (res.ok) {
            const data = await res.json();
            const info = CONTEXT_THRESHOLDS[targetCtx] || {};
            showToast(`Moderation context switched to ${info.name || targetCtx}`, 'clean');
        } else {
            showToast('Failed to switch context', 'flagged');
        }
    } catch (e) {
        console.error('Error changing moderation context:', e);
        showToast('Context switch error: network failure', 'blocked');
    }
}

function applyContextToUI(targetCtx, updateTable = true) {
    state.activeContext = targetCtx;
    // Update top switcher buttons
    document.querySelectorAll('.context-btn').forEach(btn => {
        btn.classList.toggle('active', btn.dataset.context === targetCtx);
    });
    // Update modal tab buttons
    document.querySelectorAll('.modal-tab-btn').forEach(btn => {
        const bTab = btn.dataset.tab || btn.dataset.ctx;
        btn.classList.toggle('active', bTab === targetCtx || (targetCtx === 'standard' && bTab === 'normal'));
    });
    if (updateTable) {
        renderThresholdTable(targetCtx);
    }
}

function renderThresholdTable(ctxKey) {
    const tbody = document.getElementById('modalTableBody');
    if (!tbody) return;
    const normalizedKey = ctxKey === 'normal' ? 'standard' : ctxKey;
    const ctx = CONTEXT_THRESHOLDS[normalizedKey] || CONTEXT_THRESHOLDS.standard;
    tbody.innerHTML = '';
    ctx.matrix.forEach(row => {
        const tr = document.createElement('tr');
        tr.innerHTML = `
            <td><strong>${escapeHtml(row.category)}</strong></td>
            <td><span class="threshold-pill pill-green">${escapeHtml(row.accept)}</span></td>
            <td><span class="threshold-pill pill-yellow">${escapeHtml(row.review)}</span></td>
            <td><span class="threshold-pill pill-red">${escapeHtml(row.reject)}</span></td>
        `;
        tbody.appendChild(tr);
    });
}

// Drag & Drop Image Handling
function setupDragAndDrop() {
    const dropZone = document.querySelector('.chat-main');

    dropZone.addEventListener('dragover', (e) => {
        e.preventDefault();
        dropZone.style.border = '2px dashed var(--brand)';
    });

    dropZone.addEventListener('dragleave', (e) => {
        e.preventDefault();
        dropZone.style.border = 'none';
    });

    dropZone.addEventListener('drop', (e) => {
        e.preventDefault();
        dropZone.style.border = 'none';
        if (e.dataTransfer.files && e.dataTransfer.files[0]) {
            handleImageFile(e.dataTransfer.files[0]);
        }
    });
}

// Quick Preset Fillers
window.setPreset = function(text) {
    el.messageInput.value = text;
    el.messageInput.focus();
};

window.triggerSampleImage = async function() {
    // Generate a simple test canvas image and upload
    const canvas = document.createElement('canvas');
    canvas.width = 400;
    canvas.height = 250;
    const ctx = canvas.getContext('2d');
    
    // Draw Chat themed card
    const grad = ctx.createLinearGradient(0, 0, 400, 250);
    grad.addColorStop(0, '#5865F2');
    grad.addColorStop(1, '#23A55A');
    ctx.fillStyle = grad;
    ctx.fillRect(0, 0, 400, 250);
    
    ctx.fillStyle = '#ffffff';
    ctx.font = 'bold 24px sans-serif';
    ctx.fillText('ConMod Media Test', 30, 80);
    ctx.font = '16px sans-serif';
    ctx.fillText('Image Permitted by Policy', 30, 120);
    ctx.fillText('Timestamp: ' + new Date().toLocaleTimeString(), 30, 160);

    canvas.toBlob((blob) => {
        const file = new File([blob], 'conmod_sample_image.png', { type: 'image/png' });
        handleImageFile(file);
    }, 'image/png');
};

// Utilities
function scrollToBottom() {
    setTimeout(() => {
        el.messagesScroller.scrollTop = el.messagesScroller.scrollHeight;
    }, 50);
}

function showToast(message, type = 'clean') {
    const toast = document.createElement('div');
    toast.className = `toast ${type}`;
    toast.textContent = message;
    el.toastContainer.appendChild(toast);
    setTimeout(() => {
        toast.style.opacity = '0';
        toast.style.transform = 'translateX(100%)';
        setTimeout(() => toast.remove(), 300);
    }, 4000);
}

function escapeHtml(str) {
    if (!str) return '';
    return str.replace(/&/g, '&amp;')
              .replace(/</g, '&lt;')
              .replace(/>/g, '&gt;')
              .replace(/"/g, '&quot;')
              .replace(/'/g, '&#039;');
}

function formatMessageText(text) {
    if (!text) return '';
    let escaped = escapeHtml(text);
    // Basic Markdown: **bold**, *italic*, `code`
    escaped = escaped.replace(/\*\*(.*?)\*\*/g, '<strong>$1</strong>');
    escaped = escaped.replace(/\*(.*?)\*/g, '<em>$1</em>');
    escaped = escaped.replace(/`([^`]+)`/g, '<code style="background:rgba(0,0,0,0.3);padding:2px 4px;border-radius:3px;">$1</code>');
    return escaped;
}

window.openLightbox = function(url) {
    window.open(url, '_blank');
};
