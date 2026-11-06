/**
 * ConMod Platform - Supabase Auth & Protected Routes Integration
 * Connects Supabase Authentication, Google OAuth, and Supabase Storage to ConMod.
 */
(function (global) {
    'use strict';

    const config = global.CONMOD_SUPABASE_CONFIG || { url: '', anonKey: '', storageBucket: 'chat-images' };
    let client = null;

    function isConfigured() {
        const url = config.url || localStorage.getItem('conmod_supabase_url');
        const anonKey = config.anonKey || localStorage.getItem('conmod_supabase_anon_key');
        return Boolean(url && anonKey && global.supabase);
    }

    function getClient() {
        if (!client && isConfigured()) {
            const url = config.url || localStorage.getItem('conmod_supabase_url');
            const anonKey = config.anonKey || localStorage.getItem('conmod_supabase_anon_key');
            client = global.supabase.createClient(url, anonKey, {
                auth: {
                    persistSession: true,
                    autoRefreshToken: true,
                    detectSessionInUrl: true
                }
            });
        }
        return client;
    }

    /**
     * Synchronize a Supabase session with the Java Chat platform backend.
     * Exchanges Supabase JWT for a ConMod server session and cookie.
     */
    async function syncBackendSession(session, selectedRole, portal) {
        if (!session || !session.access_token) return null;
        const user = session.user || {};
        const meta = user.user_metadata || {};
        const appMeta = user.app_metadata || {};

        const username = meta.username || meta.preferred_username || (user.email ? user.email.split('@')[0] : 'user');
        const role = selectedRole || appMeta.role || meta.role || 'USER';

        try {
            const res = await fetch('/api/auth/supabase-session', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                credentials: 'same-origin',
                body: JSON.stringify({
                    access_token: session.access_token,
                    user_id: user.id,
                    email: user.email,
                    username: username,
                    role: role,
                    portal: portal || 'chat'
                })
            });
            const data = await res.json();
            if (res.ok) {
                localStorage.setItem('conmod_auth_provider', 'supabase');
                localStorage.setItem('conmod_user_role', role);
                return data;
            }
            throw new Error(data.message || 'Backend session sync failed');
        } catch (err) {
            console.error('[SupabaseAuth] Backend sync error:', err);
            throw err;
        }
    }

    /**
     * Sign in using Email and Password via Supabase Auth.
     */
    async function signInWithEmail(email, password, role, portal) {
        const sb = getClient();
        if (!sb) throw new Error('Supabase client is not configured.');

        const { data, error } = await sb.auth.signInWithPassword({ email, password });
        if (error) throw error;

        return await syncBackendSession(data.session, role, portal);
    }

    /**
     * Sign up a new user using Email and Password via Supabase Auth.
     */
    async function signUpWithEmail(email, password, username, role) {
        const sb = getClient();
        if (!sb) throw new Error('Supabase client is not configured.');

        const chosenRole = role || 'USER';
        const { data, error } = await sb.auth.signUp({
            email,
            password,
            options: {
                data: {
                    username: username || email.split('@')[0],
                    role: chosenRole
                }
            }
        });
        if (error) throw error;
        return data;
    }

    /**
     * Sign in using Google OAuth via Supabase Auth.
     */
    async function signInWithGoogle(portal, role) {
        const sb = getClient();
        if (!sb) throw new Error('Supabase client is not configured.');

        const targetPortal = portal || 'chat';
        const targetPage = targetPortal === 'staff' ? '/staff.html' : '/index.html';
        const redirectUrl = window.location.origin + targetPage + '?auth=supabase_callback';

        localStorage.setItem('conmod_pending_role', role || 'USER');
        localStorage.setItem('conmod_pending_portal', targetPortal);

        const { data, error } = await sb.auth.signInWithOAuth({
            provider: 'google',
            options: {
                redirectTo: redirectUrl,
                queryParams: {
                    access_type: 'offline',
                    prompt: 'consent'
                }
            }
        });
        if (error) throw error;
        return data;
    }

    /**
     * Sign out from both Supabase and the ConMod Java platform.
     */
    async function signOut() {
        const sb = getClient();
        if (sb) {
            try { await sb.auth.signOut(); } catch (e) { /* ignore */ }
        }
        localStorage.removeItem('conmod_auth_provider');
        localStorage.removeItem('conmod_user_role');
        try {
            await fetch('/api/auth/logout', { method: 'POST', credentials: 'same-origin' });
        } catch (e) { /* ignore */ }
        window.location.href = '/login.html';
    }

    /**
     * Route Protection Guard for client pages (index.html, staff.html).
     */
    async function requireAuth(options) {
        const opts = options || {};
        const staffOnly = Boolean(opts.staffOnly);

        // 1. Check for OAuth callback in URL hash/query
        const sb = getClient();
        if (sb) {
            const { data: { session } } = await sb.auth.getSession();
            if (session) {
                const pendingRole = localStorage.getItem('conmod_pending_role') || 'USER';
                const pendingPortal = localStorage.getItem('conmod_pending_portal') || (staffOnly ? 'staff' : 'chat');
                localStorage.removeItem('conmod_pending_role');
                localStorage.removeItem('conmod_pending_portal');
                try {
                    await syncBackendSession(session, pendingRole, pendingPortal);
                } catch (e) {
                    console.warn('[SupabaseAuth] Session already synced or warning:', e);
                }
            }
        }

        // 2. Validate current session with Java Backend
        try {
            const res = await fetch('/api/auth/me', { credentials: 'same-origin' });
            if (!res.ok) {
                window.location.href = '/login.html' + (staffOnly ? '?portal=staff' : '');
                return false;
            }
            const data = await res.json();
            const account = (data.session && data.session.account) || {};
            const role = account.role || 'USER';

            if (staffOnly && role !== 'MODERATOR' && role !== 'ADMIN') {
                window.location.href = '/index.html?denied=staff';
                return false;
            }

            return { session: data.session, account: account };
        } catch (err) {
            console.error('[SupabaseAuth] Auth guard check failed:', err);
            window.location.href = '/login.html';
            return false;
        }
    }

    /**
     * Upload an image attachment directly to Supabase Storage bucket ('chat-images').
     */
    async function uploadImageAttachment(file) {
        const sb = getClient();
        if (!sb) {
            throw new Error('Supabase Storage is not configured. Falling back to local upload.');
        }

        const bucket = config.storageBucket || 'chat-images';
        const fileExt = file.name.split('.').pop() || 'png';
        const fileName = `attachments/${Date.now()}_${Math.random().toString(36).substring(2, 9)}.${fileExt}`;

        const { data, error } = await sb.storage.from(bucket).upload(fileName, file, {
            cacheControl: '3600',
            upsert: false
        });

        if (error) throw error;

        const { data: publicData } = sb.storage.from(bucket).getPublicUrl(fileName);
        return {
            filename: file.name,
            storagePath: fileName,
            url: publicData.publicUrl,
            contentType: file.type,
            sizeBytes: file.size
        };
    }

    /**
     * Store message into Supabase database ('messages' table).
     */
    async function persistMessage(msg, channelId, deliveryState) {
        const sb = getClient();
        if (!sb || !msg) return;
        try {
            const author = msg.author || {};
            const att = msg.attachment || {};
            const textContent = msg.content || msg.text || '';
            const res = await sb.from('messages').upsert({
                id: msg.id || 'msg_' + Date.now(),
                channel_id: channelId || msg.channelId || 'ch-general',
                author_id: author.id || 'anon',
                author_name: author.displayName || author.name || 'User',
                author_role: author.role || 'USER',
                avatar_color: author.avatarColor || '#5865F2',
                text: textContent,
                attachment_filename: att.filename || null,
                attachment_url: att.url || null,
                attachment_type: att.contentType || null,
                attachment_size: att.sizeBytes || null,
                delivery_state: deliveryState || msg.deliveryState || 'DELIVERED'
            });
            console.log('[Supabase Database] Message saved:', msg.id, res);
        } catch (e) {
            console.warn('[Supabase Database] Message persistence note:', e);
        }
    }

    /**
     * Store review item into Supabase database ('moderation_reviews' table).
     */
    async function persistReview(result, msg) {
        const sb = getClient();
        if (!sb || !result) return;
        try {
            const v = result.verdict || {};
            const author = (msg && msg.author) || {};
            await sb.from('moderation_reviews').upsert({
                id: result.reviewId || 'rev_' + Date.now(),
                message_id: (msg && msg.id) || result.trackedId || 'msg_' + Date.now(),
                author_name: author.displayName || author.name || 'User',
                content_text: (msg && (msg.content || msg.text)) || '',
                status: 'PENDING',
                verdict: v.status || 'REVIEW',
                toxic_score: v.scores ? v.scores.toxic : null,
                threat_score: v.scores ? v.scores.threat : null,
                insult_score: v.scores ? v.scores.insult : null,
                hate_score: v.scores ? v.scores.identity_hate : null,
                reasons: result.reason || (v.reasons ? v.reasons.join(', ') : null)
            });
            console.log('[Supabase Database] Moderation review saved:', result.reviewId);
        } catch (e) {
            console.warn('[Supabase Database] Review persistence note:', e);
        }
    }

    /**
     * Sync user account to Supabase 'profiles' table.
     */
    async function syncProfile(account) {
        const sb = getClient();
        if (!sb || !account) return;
        try {
            await sb.from('profiles').upsert({
                id: account.id || 'acc-' + account.username,
                username: account.username,
                display_name: account.displayName || account.username,
                role: account.role || 'USER',
                avatar_color: account.avatarColor || '#5865F2'
            });
            console.log('[Supabase Database] Profile synced:', account.username);
        } catch (e) {
            console.warn('[Supabase Database] Profile sync note:', e);
        }
    }

    // Export to global scope
    global.ConModSupabase = {
        isConfigured,
        getClient,
        signInWithEmail,
        signUpWithEmail,
        signInWithGoogle,
        signOut,
        requireAuth,
        uploadImageAttachment,
        persistMessage,
        persistReview,
        syncProfile,
        syncBackendSession
    };

})(window);

