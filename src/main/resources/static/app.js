/* SaliChat frontend: vanilla JS + a tiny dependency-free STOMP-over-WebSocket client. */
(function () {
    "use strict";

    const API = "/api";
    const WS_URL = (location.protocol === "https:" ? "wss://" : "ws://") + location.host + "/ws";
    const TOKEN_KEY = "salichat.chat.token";
    const RECONNECT_DELAY_MS = 3000;
    const ROOM_REFRESH_MS = 10000;

    const state = {
        token: localStorage.getItem(TOKEN_KEY),
        user: null,
        rooms: [],
        currentRoomId: null,
        stomp: null,
        connected: false,
        manualLogout: false,
        reconnectTimer: null,
        roomRefreshTimer: null,
        typingUsers: new Map(),
        typingSent: false,
        typingStopTimer: null,
        toastTimer: null,
        authMode: "login"
    };

    // ---------------------------------------------------------------- DOM helpers
    const $ = (id) => document.getElementById(id);

    function el(tag, className, text) {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text !== undefined) node.textContent = text;
        return node;
    }

    function show(node, visible) {
        node.hidden = !visible;
    }

    function initials(name) {
        const parts = (name || "").trim().split(/\s+/).filter(Boolean);
        if (parts.length === 0) return "?";
        return parts.slice(0, 2).map((p) => p[0]).join("").toUpperCase();
    }

    function formatTime(value) {
        const date = new Date(value);
        if (Number.isNaN(date.getTime())) return "";
        const now = new Date();
        const sameDay = date.toDateString() === now.toDateString();
        return sameDay
            ? date.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })
            : date.toLocaleString([], { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" });
    }

    function showToast(message) {
        const toast = $("toast");
        toast.textContent = message;
        toast.hidden = false;
        clearTimeout(state.toastTimer);
        state.toastTimer = setTimeout(() => { toast.hidden = true; }, 3800);
    }

    // ---------------------------------------------------------------- REST helper
    async function api(path, { method = "GET", body, auth = true } = {}) {
        const headers = { Accept: "application/json" };
        if (body !== undefined) headers["Content-Type"] = "application/json";
        if (auth && state.token) headers.Authorization = "Bearer " + state.token;

        let res;
        try {
            res = await fetch(API + path, {
                method,
                headers,
                body: body === undefined ? undefined : JSON.stringify(body)
            });
        } catch (err) {
            throw new Error("Cannot reach the server. Is it running?");
        }

        const text = await res.text();
        let data = null;
        if (text) {
            try { data = JSON.parse(text); } catch (err) { data = null; }
        }
        if (!res.ok) {
            const error = new Error((data && (data.error || data.message)) || "Request failed (" + res.status + ")");
            error.status = res.status;
            throw error;
        }
        return data;
    }

    // ---------------------------------------------------------------- STOMP client (WebSocket + STOMP 1.2)
    class StompClient {
        constructor(url, handlers) {
            this.url = url;
            this.handlers = handlers;
            this.ws = null;
            this.connected = false;
            this.closedByUser = false;
            this.buffer = "";
            this.seq = 0;
            this.subscriptions = new Map(); // key -> { id, destination, callback, active }
        }

        connect(token) {
            this.closedByUser = false;
            let ws;
            try {
                ws = new WebSocket(this.url, ["v12.stomp"]);
            } catch (err) {
                this.handlers.onClose && this.handlers.onClose();
                return;
            }
            this.ws = ws;

            ws.onopen = () => {
                this.raw("CONNECT", {
                    "accept-version": "1.2",
                    host: location.host,
                    "heart-beat": "0,0",
                    Authorization: "Bearer " + token
                });
            };
            ws.onmessage = (event) => {
                if (typeof event.data === "string") this.onData(event.data);
            };
            ws.onerror = () => { /* onclose will follow */ };
            ws.onclose = () => {
                this.connected = false;
                this.buffer = "";
                this.ws = null;
                if (!this.closedByUser) {
                    this.handlers.onClose && this.handlers.onClose();
                }
            };
        }

        disconnect() {
            this.closedByUser = true;
            if (this.connected) {
                try { this.raw("DISCONNECT", {}); } catch (err) { /* ignore */ }
            }
            if (this.ws) {
                try { this.ws.close(); } catch (err) { /* ignore */ }
            }
            this.ws = null;
            this.connected = false;
            this.subscriptions.clear();
        }

        subscribe(key, destination, callback) {
            this.subscriptions.set(key, {
                id: "sub-" + (++this.seq),
                destination,
                callback,
                active: false
            });
            if (this.connected) this.activate(key);
        }

        activate(key) {
            const sub = this.subscriptions.get(key);
            if (!sub || sub.active || !this.connected) return;
            sub.active = true;
            this.raw("SUBSCRIBE", { id: sub.id, destination: sub.destination, ack: "auto" });
        }

        unsubscribe(key) {
            const sub = this.subscriptions.get(key);
            if (!sub) return;
            this.subscriptions.delete(key);
            if (this.connected && sub.active) this.raw("UNSUBSCRIBE", { id: sub.id });
        }

        send(destination, bodyObject) {
            if (!this.connected) throw new Error("Not connected yet");
            this.raw("SEND", { destination, "content-type": "application/json" }, JSON.stringify(bodyObject));
        }

        raw(command, headers, body) {
            if (!this.ws || this.ws.readyState !== WebSocket.OPEN) return;
            let frame = command + "\n";
            for (const key of Object.keys(headers)) {
                const value = String(headers[key]).replace(/[\r\n]/g, " ");
                frame += key + ":" + value + "\n";
            }
            frame += "\n" + (body || "") + "\u0000";
            this.ws.send(frame);
        }

        onData(chunk) {
            this.buffer += chunk;
            let index;
            while ((index = this.buffer.indexOf("\u0000")) !== -1) {
                const raw = this.buffer.slice(0, index);
                this.buffer = this.buffer.slice(index + 1);
                if (raw.trim().length > 0) this.handleFrame(raw);
            }
        }

        handleFrame(raw) {
            const normalized = raw.replace(/^\n+/, "");
            const separator = normalized.indexOf("\n\n");
            const head = separator === -1 ? normalized : normalized.slice(0, separator);
            const body = separator === -1 ? "" : normalized.slice(separator + 2);

            const lines = head.split("\n");
            const command = lines.shift().trim();
            const headers = {};
            for (const line of lines) {
                const colon = line.indexOf(":");
                if (colon > 0) {
                    headers[line.slice(0, colon).trim()] = line.slice(colon + 1).trim();
                }
            }

            if (command === "CONNECTED") {
                this.connected = true;
                for (const key of Array.from(this.subscriptions.keys())) this.activate(key);
                this.handlers.onConnect && this.handlers.onConnect();
            } else if (command === "MESSAGE") {
                for (const sub of this.subscriptions.values()) {
                    if (sub.id === headers.subscription) {
                        sub.callback(body, headers);
                        break;
                    }
                }
            } else if (command === "ERROR") {
                const message = headers.message || body || "WebSocket connection error";
                if (!this.connected) {
                    this.closedByUser = true;
                    if (this.ws) {
                        try { this.ws.close(); } catch (err) { /* ignore */ }
                    }
                    this.handlers.onAuthError && this.handlers.onAuthError(message);
                } else {
                    this.handlers.onError && this.handlers.onError(message);
                }
            }
        }
    }

    // ---------------------------------------------------------------- WebSocket lifecycle
    function setWsStatus(connected) {
        const status = $("ws-status");
        status.classList.remove("status-online", "status-offline", "status-connecting");
        if (connected === true) {
            status.classList.add("status-online");
            status.textContent = "Connected · real-time";
        } else if (connected === false) {
            status.classList.add("status-offline");
            status.textContent = "Offline · retrying…";
        } else {
            status.classList.add("status-connecting");
            status.textContent = "Connecting…";
        }
    }

    function connectSocket() {
        if (!state.token) return;
        clearTimeout(state.reconnectTimer);
        setWsStatus(null);

        const stomp = new StompClient(WS_URL, {
            onConnect: () => {
                state.connected = true;
                setWsStatus(true);
                subscribeUserQueue();
                const room = currentRoom();
                if (room && room.joined) subscribeRoom(room.id);
            },
            onError: (message) => showToast(message),
            onAuthError: (message) => {
                showToast(message);
                logout();
            },
            onClose: () => {
                state.connected = false;
                setWsStatus(false);
                if (state.token && !state.manualLogout) {
                    state.reconnectTimer = setTimeout(connectSocket, RECONNECT_DELAY_MS);
                }
            }
        });
        state.stomp = stomp;
        stomp.connect(state.token);
    }

    function subscribeUserQueue() {
        if (!state.stomp) return;
        state.stomp.subscribe("errors", "/user/queue/errors", (body) => {
            try {
                const data = JSON.parse(body);
                showToast(data.error || "Something went wrong");
            } catch (err) {
                showToast("Something went wrong");
            }
        });
    }

    function subscribeRoom(roomId) {
        if (!state.stomp) return;
        state.stomp.subscribe("room:" + roomId, "/topic/rooms/" + roomId, (body) => onIncomingMessage(roomId, body));
        state.stomp.subscribe("typing:" + roomId, "/topic/rooms/" + roomId + "/typing", (body) => onTypingEvent(roomId, body));
    }

    function unsubscribeRoom(roomId) {
        if (!state.stomp) return;
        state.stomp.unsubscribe("room:" + roomId);
        state.stomp.unsubscribe("typing:" + roomId);
    }

    // ---------------------------------------------------------------- Rooms
    function currentRoom() {
        return state.rooms.find((room) => room.id === state.currentRoomId) || null;
    }

    function renderRooms() {
        const list = $("room-list");
        list.innerHTML = "";
        if (state.rooms.length === 0) {
            list.append(el("li", "room-empty", "No rooms yet. Create the first one!"));
            return;
        }
        for (const room of state.rooms) {
            const li = el("li");
            const button = el("button", "room-item" + (room.id === state.currentRoomId ? " active" : ""));
            button.type = "button";
            const top = el("div", "room-item-top");
            top.append(el("span", "room-item-name", "# " + room.name));
            if (room.joined) top.append(el("span", "badge", "joined"));
            const sub = el("div", "room-item-sub", room.memberCount + (room.memberCount === 1 ? " member" : " members"));
            button.append(top, sub);
            button.addEventListener("click", () => selectRoom(room.id));
            li.append(button);
            list.append(li);
        }
    }

    function updateRoomMeta(room) {
        if (!room) return;
        const description = room.description ? room.description + " · " : "";
        $("room-meta").textContent = description
            + room.memberCount + (room.memberCount === 1 ? " member" : " members")
            + " · created by " + room.createdBy;
    }

    async function loadRooms() {
        try {
            state.rooms = await api("/rooms");
            renderRooms();
            const room = currentRoom();
            if (room) {
                $("room-name").textContent = "# " + room.name;
                updateRoomMeta(room);
            }
        } catch (err) {
            if (err.status === 401) {
                logout();
                return;
            }
            showToast(err.message);
        }
    }

    async function selectRoom(roomId) {
        const room = state.rooms.find((r) => r.id === roomId);
        if (!room || state.currentRoomId === roomId) return;

        stopTyping();
        if (state.currentRoomId) {
            unsubscribeRoom(state.currentRoomId);
        }
        clearTyping();
        state.currentRoomId = roomId;
        renderRooms();

        show($("empty-state"), false);
        show($("chat-panel"), true);
        $("room-name").textContent = "# " + room.name;
        updateRoomMeta(room);

        const messagesEl = $("messages");
        messagesEl.innerHTML = "";

        if (!room.joined) {
            $("join-room-name").textContent = "# " + room.name;
            show($("join-prompt"), true);
            show(messagesEl, false);
            show($("typing-indicator"), false);
            show($("message-form"), false);
            return;
        }

        show($("join-prompt"), false);
        show(messagesEl, true);
        show($("message-form"), true);
        subscribeRoom(roomId);
        messagesEl.append(el("div", "messages-placeholder", "Loading messages…"));

        try {
            const history = await api("/rooms/" + roomId + "/messages?limit=50");
            if (state.currentRoomId !== roomId) return; // user switched rooms meanwhile
            messagesEl.innerHTML = "";
            if (history.length === 0) {
                messagesEl.append(el("div", "messages-placeholder", "No messages yet — say hello 👋"));
            }
            for (const message of history) appendMessage(message, false);
            messagesEl.scrollTop = messagesEl.scrollHeight;
            $("message-input").focus();
        } catch (err) {
            if (state.currentRoomId !== roomId) return;
            messagesEl.innerHTML = "";
            messagesEl.append(el("div", "messages-placeholder", "Could not load messages: " + err.message));
        }
    }

    async function joinCurrentRoom() {
        const room = currentRoom();
        if (!room) return;
        const button = $("join-btn");
        button.disabled = true;
        button.textContent = "Joining…";
        try {
            const updated = await api("/rooms/" + room.id + "/join", { method: "POST" });
            const index = state.rooms.findIndex((r) => r.id === updated.id);
            if (index >= 0) state.rooms[index] = updated;
            state.currentRoomId = null; // force a full re-render/select of this room
            renderRooms();
            await selectRoom(updated.id);
            showToast("Joined #" + updated.name);
        } catch (err) {
            showToast(err.message);
        } finally {
            button.disabled = false;
            button.textContent = "Join room";
        }
    }

    async function handleCreateRoom(event) {
        event.preventDefault();
        const nameInput = $("new-room-name");
        const descInput = $("new-room-desc");
        const errorEl = $("new-room-error");
        const name = nameInput.value.trim();
        const description = descInput.value.trim();

        if (name.length < 2) {
            errorEl.textContent = "Room name must be at least 2 characters.";
            show(errorEl, true);
            return;
        }
        const submitButton = event.submitter || event.target.querySelector("button[type=submit]");
        if (submitButton) submitButton.disabled = true;

        try {
            const room = await api("/rooms", { method: "POST", body: { name, description } });
            state.rooms.unshift(room);
            $("new-room-form").reset();
            show($("new-room-form"), false);
            show(errorEl, false);
            renderRooms();
            await selectRoom(room.id);
        } catch (err) {
            errorEl.textContent = err.message;
            show(errorEl, true);
        } finally {
            if (submitButton) submitButton.disabled = false;
        }
    }

    // ---------------------------------------------------------------- Messages & typing
    function appendMessage(message, scroll) {
        const container = $("messages");
        const placeholder = container.querySelector(".messages-placeholder");
        if (placeholder) placeholder.remove();

        const nearBottom = container.scrollHeight - container.scrollTop - container.clientHeight < 140;
        const own = state.user && message.senderUsername === state.user.username;
        const row = el("div", "msg" + (own ? " msg-own" : ""));

        const avatar = el("div", "avatar avatar-sm" + (own ? " avatar-accent" : ""),
            initials(message.senderDisplayName || message.senderUsername));
        const main = el("div", "msg-main");
        const meta = el("div", "msg-meta");
        meta.append(
            el("span", "msg-sender", own ? "You" : (message.senderDisplayName || message.senderUsername)),
            el("span", "msg-time", formatTime(message.sentAt))
        );
        const bubble = el("div", "msg-bubble", message.content);
        main.append(meta, bubble);
        row.append(avatar, main);
        container.append(row);

        if (scroll && (nearBottom || own)) {
            container.scrollTop = container.scrollHeight;
        }
    }

    function onIncomingMessage(roomId, body) {
        if (roomId !== state.currentRoomId) return;
        let message;
        try { message = JSON.parse(body); } catch (err) { return; }
        appendMessage(message, true);
        const typing = state.typingUsers.get(message.senderUsername);
        if (typing) {
            clearTimeout(typing.timer);
            state.typingUsers.delete(message.senderUsername);
            renderTyping();
        }
    }

    function onTypingEvent(roomId, body) {
        if (roomId !== state.currentRoomId || !state.user) return;
        let event;
        try { event = JSON.parse(body); } catch (err) { return; }
        if (event.username === state.user.username) return;

        const existing = state.typingUsers.get(event.username);
        if (existing) clearTimeout(existing.timer);

        if (event.typing) {
            state.typingUsers.set(event.username, {
                displayName: event.displayName || event.username,
                timer: setTimeout(() => {
                    state.typingUsers.delete(event.username);
                    renderTyping();
                }, 3500)
            });
        } else {
            state.typingUsers.delete(event.username);
        }
        renderTyping();
    }

    function renderTyping() {
        const indicator = $("typing-indicator");
        const names = Array.from(state.typingUsers.values()).map((entry) => entry.displayName);
        if (names.length === 0) {
            indicator.hidden = true;
            indicator.textContent = "";
            return;
        }
        const text = names.join(", ") + (names.length === 1 ? " is typing…" : " are typing…");
        indicator.textContent = text;
        indicator.hidden = false;
    }

    function clearTyping() {
        for (const entry of state.typingUsers.values()) clearTimeout(entry.timer);
        state.typingUsers.clear();
        renderTyping();
    }

    function sendTyping(isTyping) {
        const room = currentRoom();
        if (!room || !room.joined || !state.stomp || !state.connected) return;
        try {
            state.stomp.send("/app/rooms/" + room.id + "/typing", { typing: isTyping });
        } catch (err) { /* ignore typing errors */ }
    }

    function stopTyping() {
        clearTimeout(state.typingStopTimer);
        state.typingStopTimer = null;
        if (state.typingSent) {
            state.typingSent = false;
            sendTyping(false);
        }
    }

    function handleTypingInput() {
        const room = currentRoom();
        if (!room || !room.joined || !state.connected) return;
        if (!state.typingSent) {
            state.typingSent = true;
            sendTyping(true);
        }
        clearTimeout(state.typingStopTimer);
        state.typingStopTimer = setTimeout(stopTyping, 1500);
    }

    function handleSendMessage(event) {
        event.preventDefault();
        const input = $("message-input");
        const content = input.value.trim();
        if (!content) return;
        const room = currentRoom();
        if (!room || !room.joined) return;
        if (!state.connected || !state.stomp) {
            showToast("Still connecting… please try again in a moment.");
            return;
        }
        try {
            stopTyping();
            state.stomp.send("/app/rooms/" + room.id + "/send", { content });
            input.value = "";
            input.focus();
        } catch (err) {
            showToast(err.message);
        }
    }

    // ---------------------------------------------------------------- Auth & session
    function setPasswordVisibility(visible) {
        const input = $("auth-password");
        const toggle = $("toggle-password");
        input.type = visible ? "text" : "password";
        toggle.setAttribute("aria-pressed", String(visible));
        toggle.setAttribute("aria-label", visible ? "Hide password" : "Show password");
        toggle.title = visible ? "Hide password" : "Show password";
        // When the password is visible, show the open eye; otherwise show the crossed eye.
        toggle.querySelector(".icon-eye").classList.toggle("is-hidden", !visible);
        toggle.querySelector(".icon-eye-off").classList.toggle("is-hidden", visible);
        // Flip the whole auth page: white while hidden -> black + yellow spotlight when shown.
        $("auth-view").classList.toggle("spotlight", visible);
    }

    function setAuthMode(mode) {
        state.authMode = mode;
        $("tab-login").classList.toggle("active", mode === "login");
        $("tab-register").classList.toggle("active", mode === "register");
        $("tab-login").setAttribute("aria-selected", mode === "login" ? "true" : "false");
        $("tab-register").setAttribute("aria-selected", mode === "register" ? "true" : "false");
        show($("display-name-field"), mode === "register");
        $("auth-submit").textContent = mode === "login" ? "Sign in" : "Create account";
        $("auth-password").autocomplete = mode === "login" ? "current-password" : "new-password";
        $("auth-form").reset();
        setPasswordVisibility(false);
        show($("auth-error"), false);
    }

    async function handleAuthSubmit(event) {
        event.preventDefault();
        const username = $("auth-username").value.trim();
        const password = $("auth-password").value;
        const displayName = $("auth-display-name").value.trim();
        const errorEl = $("auth-error");

        if (!username || !password) {
            errorEl.textContent = "Please enter a username and password.";
            show(errorEl, true);
            return;
        }
        if (state.authMode === "register" && password.length < 6) {
            errorEl.textContent = "Password must be at least 6 characters.";
            show(errorEl, true);
            return;
        }

        const submitButton = $("auth-submit");
        submitButton.disabled = true;
        try {
            const payload = state.authMode === "login"
                ? { username, password }
                : { username, password, displayName };
            const response = await api("/auth/" + state.authMode, { method: "POST", body: payload, auth: false });
            onAuthenticated(response.token, response.user);
        } catch (err) {
            errorEl.textContent = err.message;
            show(errorEl, true);
        } finally {
            submitButton.disabled = false;
        }
    }

    function onAuthenticated(token, user) {
        state.token = token;
        state.user = user;
        state.manualLogout = false;
        localStorage.setItem(TOKEN_KEY, token);

        $("auth-form").reset();
        setPasswordVisibility(false);
        show($("auth-error"), false);
        show($("auth-view"), false);
        show($("app-view"), true);

        $("me-name").textContent = user.displayName;
        $("me-username").textContent = "@" + user.username;
        $("me-avatar").textContent = initials(user.displayName || user.username);

        state.rooms = [];
        state.currentRoomId = null;
        state.typingSent = false;
        clearTyping();
        $("messages").innerHTML = "";
        $("room-list").innerHTML = "";
        show($("chat-panel"), false);
        show($("empty-state"), true);
        show($("new-room-form"), false);
        renderRooms();

        connectSocket();
        loadRooms();

        clearInterval(state.roomRefreshTimer);
        state.roomRefreshTimer = setInterval(() => {
            if (state.token) loadRooms();
        }, ROOM_REFRESH_MS);
    }

    function logout() {
        state.manualLogout = true;
        clearTimeout(state.reconnectTimer);
        clearTimeout(state.toastTimer);
        clearInterval(state.roomRefreshTimer);
        if (state.stomp) {
            state.stomp.disconnect();
            state.stomp = null;
        }
        state.token = null;
        state.user = null;
        state.rooms = [];
        state.currentRoomId = null;
        state.connected = false;
        state.typingSent = false;
        clearTyping();
        localStorage.removeItem(TOKEN_KEY);

        $("room-list").innerHTML = "";
        $("messages").innerHTML = "";
        $("toast").hidden = true;
        show($("app-view"), false);
        show($("auth-view"), true);
        setWsStatus(false);
        $("ws-status").textContent = "Disconnected";
        setAuthMode("login");
    }

    // ---------------------------------------------------------------- Wiring
    function bindEvents() {
        $("tab-login").addEventListener("click", () => setAuthMode("login"));
        $("tab-register").addEventListener("click", () => setAuthMode("register"));
        $("auth-form").addEventListener("submit", handleAuthSubmit);
        $("toggle-password").addEventListener("click", () => {
            const showPassword = $("auth-password").type === "password";
            setPasswordVisibility(showPassword);
            $("auth-password").focus();
        });

        $("logout-btn").addEventListener("click", logout);

        $("new-room-btn").addEventListener("click", () => {
            const form = $("new-room-form");
            show(form, form.hidden);
            if (!form.hidden) {
                $("new-room-name").focus();
            }
        });
        $("cancel-new-room").addEventListener("click", () => {
            $("new-room-form").reset();
            show($("new-room-form"), false);
            show($("new-room-error"), false);
        });
        $("new-room-form").addEventListener("submit", handleCreateRoom);

        $("join-btn").addEventListener("click", joinCurrentRoom);
        $("message-form").addEventListener("submit", handleSendMessage);
        $("message-input").addEventListener("input", handleTypingInput);
    }

    async function init() {
        bindEvents();
        if (state.token) {
            try {
                const me = await api("/users/me");
                onAuthenticated(state.token, me);
                return;
            } catch (err) {
                state.token = null;
                localStorage.removeItem(TOKEN_KEY);
            }
        }
        setAuthMode("login");
    }

    init();
})();
