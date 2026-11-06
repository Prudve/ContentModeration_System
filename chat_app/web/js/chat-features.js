/**
 * Chat features add-on for the chat page (index.html).
 * Owner: Engineering Team.
 *
 * Loaded after chat.js. Adds:
 *  - U1: session guard (redirect to /login.html), signed-in identity, Sign out, Staff portal link
 *  - U5: "My Messages" drawer with Delivered / Pending Review / Blocked / Removed filter,
 *        Report Message button on other users' messages, report outcomes, notifications
 *  - U6: Appeal form for Blocked / Removed messages and for an active mute / probation
 *  - U2 E2 / U5: mute and probation banner; sending is disabled while muted
 *  - U4 / U11: live removal / restoration of messages and notification badge
 *
 * chat.js calls window.ChatFeatures.* hooks (decorateCard, onMessageRemoved, ...).
 */
(function () {
    'use strict';

    const api = {
        async get(url) {
            const res = await fetch(url, { credentials: 'same-origin' });
            return handle(res);
        },
        async post(url, body) {
            const res = await fetch(url, {
                method: 'POST',
                credentials: 'same-origin',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(body || {})
            });
            return handle(res);
        }
    };

    async function handle(res) {
        let data = {};
        try { data = await res.json(); } catch (e) { /* no body */ }
        if (res.status === 401) {
            location.href = '/login.html';
            throw new Error('Not signed in');
        }
        if (!res.ok) {
            const err = new Error(data.message || ('Request failed (' + res.status + ')'));
            err.status = res.status;
            err.code = data.error;
            throw err;
        }
        return data;
    }

    function esc(s) {
        return String(s == null ? '' : s)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;').replace(/'/g, '&#039;');
    }

    function when(iso) {
        if (!iso) return '';
        const d = new Date(iso);
        return d.toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
    }

    function toast(text, kind) {
        if (typeof window.showToast === 'function') window.showToast(text, kind || 'clean');
        else if (typeof showToast === 'function') showToast(text, kind || 'clean');
    }

    const M = {
        session: null,
        account: null,
        notices: null,
        filter: 'ALL',
        tab: 'messages',
        muteTimer: null
    };

    // ================================================================ U1
    async function guard() {
        try {
            const data = await api.get('/api/auth/me');
            M.session = data.session;
            M.account = data.session.account;
            if (window.ConModSupabase && M.account) {
                window.ConModSupabase.syncProfile(M.account);
            }
        } catch (e) {
            return false;
        }
        // The server decides who the author is; show the same identity in the UI.
        if (typeof state !== 'undefined') {
            state.currentUser = {
                id: M.account.id,
                username: M.account.displayName,
                tag: M.account.username,
                avatarColor: M.account.avatarColor
            };
            try { localStorage.setItem('conmod_chat_user', JSON.stringify(state.currentUser)); } catch (e) { /* storage blocked */ }
            if (typeof renderCurrentUser === 'function') renderCurrentUser();
            if (typeof renderMembers === 'function' && state.members) renderMembers(state.members);
        }
        const nick = document.getElementById('nicknameInput');
        if (nick) {
            nick.disabled = true;
            nick.title = 'Your display name comes from your account.';
        }
        return true;
    }

    async function logout() {
        try { await api.post('/api/auth/logout'); } catch (e) { /* ignore */ }
        try { localStorage.removeItem('conmod_chat_user'); } catch (e) { /* ignore */ }
        location.href = '/login.html';
    }

    // ===================================================== header & banner
    function buildHeader() {
        const right = document.querySelector('.chat-header-right');
        if (!right) return;
        const box = document.createElement('div');
        box.className = 'cm-header-actions';
        box.innerHTML = `
            <button class="cm-btn" id="cmMyMessagesBtn" title="Your message statuses, appeals and reports">
                <span aria-hidden="true">📨</span><span class="cm-label">My Messages</span>
                <span class="cm-badge" id="cmUnread" hidden>0</span>
            </button>
            ${M.account.isStaff ? '<a class="cm-btn" href="/staff.html" title="Open the staff console"><span aria-hidden="true">🛡️</span><span class="cm-label">Staff</span></a>' : ''}
            <button class="cm-btn" id="cmLogoutBtn" title="Sign out of ${esc(M.account.username)}">
                <span aria-hidden="true">⎋</span><span class="cm-label">Sign out</span>
            </button>`;
        right.appendChild(box);
        document.getElementById('cmMyMessagesBtn').addEventListener('click', () => openDrawer('messages'));
        document.getElementById('cmLogoutBtn').addEventListener('click', logout);

        const wrapper = document.querySelector('.chat-input-wrapper');
        if (wrapper) {
            const banner = document.createElement('div');
            banner.id = 'cmBanner';
            wrapper.insertBefore(banner, wrapper.firstChild);
        }
    }

    async function refreshNotices() {
        try {
            M.notices = await api.get('/api/chat/notices');
        } catch (e) {
            return;
        }
        const badge = document.getElementById('cmUnread');
        if (badge) {
            badge.textContent = M.notices.unread;
            badge.hidden = !M.notices.unread;
        }
        renderBanner();
        if (isDrawerOpen() && M.tab === 'notifications') renderTab();
    }

    function setComposerLocked(locked, why) {
        const input = document.getElementById('messageInput');
        const send = document.getElementById('sendBtn');
        if (!input || !send) return;
        const ch = typeof state !== 'undefined' && state.guild
            ? state.guild.channels.find(c => c.id === state.activeChannelId) : null;
        const readOnly = ch && ch.type === 'AUDIT_LOGS';
        if (locked) {
            input.disabled = true;
            send.disabled = true;
            input.placeholder = why;
        } else if (!readOnly && input.dataset.cmLocked === '1') {
            input.disabled = false;
            send.disabled = false;
            input.placeholder = ch ? `Message #${ch.name}` : 'Message';
        }
        input.dataset.cmLocked = locked ? '1' : '0';
    }

    function renderBanner() {
        const banner = document.getElementById('cmBanner');
        if (!banner || !M.notices) return;
        clearInterval(M.muteTimer);
        const r = M.notices.restrictions || {};
        if (r.mute) {
            let left = r.mute.secondsLeft;
            const draw = () => {
                const m = Math.floor(left / 60), s = left % 60;
                banner.className = 'cm-banner mute';
                banner.innerHTML = `<span>🔇 <strong>You are muted</strong> for ${m}:${String(s).padStart(2, '0')} more. Reason: ${esc(r.mute.reason)}</span>
                    <button class="cm-btn" data-penalty="${esc(r.mute.penaltyId)}">Appeal</button>`;
                banner.querySelector('button').onclick = () => openAppealDialog({ targetType: 'PENALTY', targetId: r.mute.penaltyId, summary: 'Mute: ' + r.mute.reason });
                setComposerLocked(true, '🔇 You are muted and cannot send messages right now');
                if (--left < 0) { clearInterval(M.muteTimer); refreshNotices(); }
            };
            draw();
            M.muteTimer = setInterval(draw, 1000);
            return;
        }
        setComposerLocked(false);
        if (r.probation) {
            banner.className = 'cm-banner probation';
            banner.innerHTML = `<span>⚠️ <strong>Your account is on probation.</strong> ${esc(r.probation.reason || '')}</span>
                <button class="cm-btn">Appeal</button>`;
            banner.querySelector('button').onclick = () => openAppealDialog({ targetType: 'PENALTY', targetId: r.probation.penaltyId, summary: 'Probation: ' + (r.probation.reason || '') });
        } else {
            banner.className = '';
            banner.innerHTML = '';
        }
    }

    // =========================================== per-message report (U5)
    function decorateCard(card, msg) {
        if (!M.account || !card || !msg) return;
        const author = msg.author || {};
        if (msg.isSystem || author.isBot || author.id === M.account.id) return;
        const btn = document.createElement('button');
        btn.className = 'cm-report-btn';
        btn.type = 'button';
        btn.title = 'Report this message to the moderators';
        btn.textContent = '⚑ Report';
        btn.addEventListener('click', () => openReportDialog(msg));
        card.appendChild(btn);
    }

    function onMessageRemoved(data) {
        const card = document.querySelector(`.message-card[data-msg-id="${CSS.escape(data.id)}"]`);
        if (card) {
            card.classList.add('cm-removed-flash');
            setTimeout(() => card.remove(), 450);
        }
    }

    function onMessageRestored(msg) {
        if (typeof state !== 'undefined' && msg.channelId === state.activeChannelId && typeof switchChannel === 'function') {
            switchChannel(state.activeChannelId); // reload to keep chronological order
        }
    }

    function onNotificationsChanged(data) {
        if (M.account && data && data.userId === M.account.id) {
            refreshNotices();
            if (isDrawerOpen()) renderTab();
        }
    }

    // ============================================================ dialog
    let dialogEl = null;

    function dialog({ title, intro, quote, placeholder, min, max, submitLabel, onSubmit }) {
        if (!dialogEl) {
            dialogEl = document.createElement('div');
            dialogEl.className = 'cm-dialog-overlay';
            dialogEl.setAttribute('role', 'dialog');
            dialogEl.setAttribute('aria-modal', 'true');
            document.body.appendChild(dialogEl);
            dialogEl.addEventListener('click', (e) => { if (e.target === dialogEl) closeDialog(); });
            document.addEventListener('keydown', (e) => { if (e.key === 'Escape' && dialogEl.classList.contains('open')) closeDialog(); });
        }
        dialogEl.innerHTML = `
            <div class="cm-dialog">
                <h2>${esc(title)}</h2>
                <p>${esc(intro)}</p>
                ${quote ? `<div class="cm-quote">${esc(quote)}</div>` : ''}
                <textarea class="cm-textarea" id="cmDialogText" maxlength="${max}" placeholder="${esc(placeholder)}"></textarea>
                <div class="cm-counter" id="cmDialogCount">0 / ${max}</div>
                <div class="cm-error" id="cmDialogError" role="alert"></div>
                <div class="cm-dialog-actions">
                    <button class="cm-btn" id="cmDialogCancel" type="button">Cancel</button>
                    <button class="cm-btn primary" id="cmDialogSubmit" type="button">${esc(submitLabel)}</button>
                </div>
            </div>`;
        dialogEl.classList.add('open');
        const ta = document.getElementById('cmDialogText');
        const count = document.getElementById('cmDialogCount');
        const err = document.getElementById('cmDialogError');
        ta.addEventListener('input', () => { count.textContent = `${ta.value.length} / ${max}`; err.textContent = ''; });
        document.getElementById('cmDialogCancel').onclick = closeDialog;
        document.getElementById('cmDialogSubmit').onclick = async () => {
            const text = ta.value.trim();
            if (text.length < min) {
                err.textContent = text.length === 0 ? 'Please write an explanation.' : `Please write at least ${min} characters.`;
                ta.focus();
                return;
            }
            const btn = document.getElementById('cmDialogSubmit');
            btn.disabled = true;
            try {
                await onSubmit(text);
                closeDialog();
            } catch (e) {
                err.textContent = e.message;
                btn.disabled = false;
            }
        };
        setTimeout(() => ta.focus(), 30);
    }

    function closeDialog() {
        if (dialogEl) dialogEl.classList.remove('open');
    }

    function openReportDialog(msg) {
        dialog({
            title: 'Report message',
            intro: 'Tell the moderators what is wrong. The message stays visible until a moderator decides.',
            quote: `${(msg.author && msg.author.username) || 'User'}: ${msg.content || '[image]'}`,
            placeholder: 'e.g. harassment, scam link, threat...',
            min: 3, max: 500, submitLabel: 'Send report',
            onSubmit: async (reason) => {
                const r = await api.post('/api/chat/reports', { messageId: msg.id, reason });
                toast(r.joinedExistingCase ? '⚑ Report added to an existing case.' : '⚑ Report sent to the moderators.', 'clean');
            }
        });
    }

    function openAppealDialog({ targetType, targetId, summary }) {
        dialog({
            title: 'Appeal decision',
            intro: 'You can appeal each decision once. Explain why it should be reconsidered.',
            quote: summary,
            placeholder: 'Why should a moderator reconsider this?',
            min: 10, max: 1000, submitLabel: 'Submit appeal',
            onSubmit: async (reason) => {
                await api.post('/api/chat/appeals', { targetType, targetId, reason });
                toast('📝 Appeal submitted.', 'clean');
                if (isDrawerOpen()) renderTab();
            }
        });
    }

    // ===================================================== drawer (U5/U6)
    let drawer = null;

    function isDrawerOpen() {
        return drawer && drawer.classList.contains('open');
    }

    function buildDrawer() {
        drawer = document.createElement('div');
        drawer.className = 'cm-overlay';
        drawer.innerHTML = `
            <aside class="cm-drawer" role="dialog" aria-modal="true" aria-labelledby="cmDrawerTitle">
                <div class="cm-drawer-head">
                    <div class="cm-drawer-title" id="cmDrawerTitle">My Messages</div>
                    <button class="cm-close" id="cmDrawerClose" aria-label="Close">✕</button>
                </div>
                <div class="cm-tabs" role="tablist">
                    <button class="cm-tab" data-tab="messages">Messages</button>
                    <button class="cm-tab" data-tab="appeals">Appeals</button>
                    <button class="cm-tab" data-tab="reports">My reports</button>
                    <button class="cm-tab" data-tab="notifications">Notifications</button>
                </div>
                <div class="cm-drawer-body" id="cmDrawerBody"></div>
            </aside>`;
        document.body.appendChild(drawer);
        drawer.addEventListener('click', (e) => { if (e.target === drawer) closeDrawer(); });
        drawer.querySelector('#cmDrawerClose').onclick = closeDrawer;
        drawer.querySelectorAll('.cm-tab').forEach(t => t.onclick = () => { M.tab = t.dataset.tab; renderTab(); });
        document.addEventListener('keydown', (e) => {
            if (e.key === 'Escape' && isDrawerOpen() && !(dialogEl && dialogEl.classList.contains('open'))) closeDrawer();
        });
    }

    function openDrawer(tab) {
        if (!drawer) buildDrawer();
        M.tab = tab || 'messages';
        drawer.classList.add('open');
        renderTab();
    }

    function closeDrawer() {
        if (drawer) drawer.classList.remove('open');
    }

    async function renderTab() {
        drawer.querySelectorAll('.cm-tab').forEach(t => t.classList.toggle('active', t.dataset.tab === M.tab));
        const body = drawer.querySelector('#cmDrawerBody');
        body.innerHTML = '<div class="cm-empty">Loading...</div>';
        try {
            if (M.tab === 'messages') await renderMessages(body);
            else if (M.tab === 'appeals') await renderAppeals(body);
            else if (M.tab === 'reports') await renderReports(body);
            else await renderNotifications(body);
        } catch (e) {
            body.innerHTML = `<div class="cm-empty">${esc(e.message)}</div>`;
        }
    }

    const FILTERS = [
        ['ALL', 'All'], ['DELIVERED', 'Delivered'], ['PENDING_REVIEW', 'Pending Review'],
        ['BLOCKED', 'Blocked'], ['REMOVED', 'Removed']
    ];

    async function renderMessages(body) {
        const [data, appeals] = await Promise.all([
            api.get('/api/chat/my-messages?status=' + encodeURIComponent(M.filter)),
            api.get('/api/chat/appeals')
        ]);
        const appealById = {};
        (appeals.appeals || []).forEach(a => { appealById[a.id] = a; });

        const chips = FILTERS.map(([k, l]) =>
            `<button class="cm-chip ${M.filter === k ? 'active' : ''}" data-f="${k}">${l}</button>`).join('');
        const items = (data.messages || []).map(m => {
            const appeal = m.appealId ? appealById[m.appealId] : null;
            return `
            <div class="cm-item ${esc(m.state)}">
                <div class="cm-item-top">
                    <span class="cm-pill ${esc(m.state)}">${esc(m.stateLabel)}</span>
                    <span>#${esc(m.channelName)}</span><span>·</span><span>${esc(when(m.createdAt))}</span>
                    ${m.hasAttachment ? '<span>· 🖼️ image</span>' : ''}
                </div>
                <div class="cm-item-text">${esc(m.content || '[image only]')}</div>
                <div class="cm-item-reason">${esc(m.stateExplanation)}${m.state !== 'DELIVERED' && m.reason ? ' ' + esc(m.reason) : ''}</div>
                <div class="cm-item-actions">
                    ${m.canAppeal ? `<button class="cm-btn" data-appeal="${esc(m.id)}">Appeal</button>` : ''}
                    ${appeal ? `<span class="cm-pill ${esc(appeal.state)}">Appeal: ${esc(appeal.stateLabel)}</span>` : ''}
                    ${appeal && appeal.resolutionNote ? `<span class="cm-item-reason">${esc(appeal.resolutionNote)}</span>` : ''}
                </div>
            </div>`;
        }).join('');
        body.innerHTML = `<div class="cm-filters" role="group" aria-label="Filter by status">${chips}</div>
            ${items || `<div class="cm-empty">${esc(data.emptyMessage || 'No messages yet.')}</div>`}`;
        body.querySelectorAll('.cm-chip').forEach(c => c.onclick = () => { M.filter = c.dataset.f; renderTab(); });
        body.querySelectorAll('[data-appeal]').forEach(b => b.onclick = () => {
            const m = data.messages.find(x => x.id === b.dataset.appeal);
            openAppealDialog({ targetType: 'MESSAGE', targetId: m.id, summary: `${m.stateLabel} in #${m.channelName}: ${m.content || '[image]'}` });
        });
    }

    async function renderAppeals(body) {
        const data = await api.get('/api/chat/appeals');
        const list = (data.appeals || []).slice().reverse();
        body.innerHTML = list.length ? list.map(a => `
            <div class="cm-item">
                <div class="cm-item-top">
                    <span class="cm-pill ${esc(a.state)}">${esc(a.stateLabel)}</span>
                    <span>${a.targetType === 'PENALTY' ? 'Account restriction' : 'Message'}</span><span>·</span><span>${esc(when(a.submittedAt))}</span>
                </div>
                <div class="cm-item-text">${esc(a.targetSummary)}</div>
                <div class="cm-item-reason"><strong>Your reason:</strong> ${esc(a.reason)}</div>
                ${a.resolutionNote ? `<div class="cm-item-reason"><strong>Moderator:</strong> ${esc(a.resolutionNote)}</div>` : ''}
            </div>`).join('') : '<div class="cm-empty">You have not submitted any appeals.</div>';
    }

    async function renderReports(body) {
        const data = await api.get('/api/chat/reports');
        const list = (data.reports || []).slice().reverse();
        body.innerHTML = list.length ? list.map(r => `
            <div class="cm-item">
                <div class="cm-item-top"><span class="cm-pill ${esc(r.status)}">${esc(r.status)}</span><span>${esc(when(r.updatedAt))}</span></div>
                <div class="cm-item-text">${esc(r.outcome)}</div>
                <div class="cm-item-reason"><strong>Your reason:</strong> ${esc(r.myReason)}</div>
            </div>`).join('') : '<div class="cm-empty">You have not reported any messages.</div>';
    }

    async function renderNotifications(body) {
        await refreshNotices();
        const list = (M.notices && M.notices.notifications) || [];
        body.innerHTML = list.length ? list.map(n => `
            <div class="cm-item ${n.read ? '' : 'PENDING_REVIEW'}">
                <div class="cm-item-top"><span>${esc(when(n.at))}</span>${n.read ? '' : '<span class="cm-pill PENDING">new</span>'}</div>
                <div class="cm-item-text">${esc(n.text)}</div>
            </div>`).join('') : '<div class="cm-empty">No notifications.</div>';
        if (M.notices && M.notices.unread) {
            api.post('/api/chat/notices/read').then(() => {
                const badge = document.getElementById('cmUnread');
                if (badge) badge.hidden = true;
            }).catch(() => {});
        }
    }

    // ================================================================ init
    window.ChatFeatures = {
        decorateCard,
        onMessageRemoved,
        onMessageRestored,
        onNotificationsChanged,
        refreshNotices,
        openDrawer,
        get account() { return M.account; }
    };

    document.addEventListener('DOMContentLoaded', async () => {
        const ok = await guard();
        if (!ok) return;
        buildHeader();
        refreshNotices();
        // Decorate cards that chat.js rendered before the session was known.
        if (typeof state !== 'undefined' && typeof switchChannel === 'function') {
            switchChannel(state.activeChannelId);
        }
    });
})();
