// The only script of Kodic. Passkey ceremonies for buttons with data-webauthn="login" or "register", the passkey
// confirmation of forms and buttons with data-confirm="passkey" (step-up), copy buttons and the time zone cookie. The look follows one state: dispatch() changes data-state on the scene, render() only updates texts,
// everything visible hangs on that attribute in kodic.css. No library, no build step, no innerHTML.
"use strict";

// The server renders every time in this zone. The cookie outlives the session, so it is there after a browser restart.
document.cookie = "__Host-kodic_tz=" + Intl.DateTimeFormat().resolvedOptions().timeZone + "; Path=/; Max-Age=31536000; Secure; SameSite=Lax";

const state = { value: "idle" };

function render() {
    const scene = document.querySelector(".scene");
    if (scene) scene.dataset.state = state.value;
    const label = document.getElementById("orb-label");
    if (label && label.dataset[state.value]) label.textContent = label.dataset[state.value];
}

function dispatch(value, message, kind, step) {
    state.value = value;
    render();
    const line = document.getElementById("message");
    if (line) {
        line.textContent = message || "";
        line.className = "message" + (kind ? " " + kind : "");
        if (step) {
            const strong = document.createElement("strong");
            strong.textContent = step;
            line.prepend(strong, " ");
        }
        // On a phone the line of the account page can be below the window, the sign-in pages always show it
        if (message && !document.querySelector(".scene")) line.scrollIntoView({ block: "nearest" });
    }
}

function base64UrlToBuffer(value) {
    const base64 = value.replace(/-/g, "+").replace(/_/g, "/");
    const padded = base64 + "=".repeat((4 - (base64.length % 4)) % 4);
    return Uint8Array.from(atob(padded), (character) => character.charCodeAt(0)).buffer;
}

function bufferToBase64Url(buffer) {
    let binary = "";
    new Uint8Array(buffer).forEach((byte) => { binary += String.fromCharCode(byte); });
    return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function postJson(url, body) {
    const response = await fetch(url, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        credentials: "same-origin",
        body: JSON.stringify(body)
    });
    const data = await response.json().catch(() => ({ error: "Unexpected answer from the server." }));
    if (!response.ok || data.error) throw new Error(data.error || "Request failed.");
    return data;
}

function fieldValue(id) {
    const element = document.getElementById(id);
    return element ? element.value.trim() : "";
}

function registrationJson(credential) {
    const response = credential.response;
    return {
        type: credential.type,
        id: credential.id,
        rawId: bufferToBase64Url(credential.rawId),
        response: {
            attestationObject: bufferToBase64Url(response.attestationObject),
            clientDataJSON: bufferToBase64Url(response.clientDataJSON),
            transports: typeof response.getTransports === "function" ? response.getTransports() : []
        },
        clientExtensionResults: {}
    };
}

function assertionJson(credential) {
    const response = credential.response;
    const result = {
        type: credential.type,
        id: credential.id,
        rawId: bufferToBase64Url(credential.rawId),
        response: {
            authenticatorData: bufferToBase64Url(response.authenticatorData),
            clientDataJSON: bufferToBase64Url(response.clientDataJSON),
            signature: bufferToBase64Url(response.signature)
        },
        clientExtensionResults: {}
    };
    if (response.userHandle) result.response.userHandle = bufferToBase64Url(response.userHandle);
    return result;
}

// The countdown ring of the sign-in pages runs as long as the server lets the passkey dialog run. Setting a custom
// property through the CSSOM is allowed by the CSP, unlike a style attribute.
function countdown(options) {
    const scene = document.querySelector(".scene");
    if (scene && options.timeout) scene.style.setProperty("--timeout", options.timeout + "ms");
}

async function assertion(startUrl, finishUrl, extra) {
    const start = await postJson(startUrl, {});
    const options = start.publicKey;
    countdown(options);
    options.challenge = base64UrlToBuffer(options.challenge);
    (options.allowCredentials || []).forEach((descriptor) => { descriptor.id = base64UrlToBuffer(descriptor.id); });
    const credential = await navigator.credentials.get({ publicKey: options });
    return postJson(finishUrl, Object.assign({ ceremonyId: start.ceremonyId, credential: assertionJson(credential) }, extra));
}

function login(button) {
    return assertion(button.dataset.start, button.dataset.finish, { return: button.dataset.return });
}

// The first of the two dialogs on the account page. Whoever offers the new security key here gets a cancelled dialog,
// so the error says that this was the confirmation and that the new passkey comes after it.
async function confirmBeforeAdding() {
    dispatch("waiting", "confirm it is you, with a passkey you already have.", null, "Step 1 of 2:");
    try {
        const result = await assertion("/account/confirm/start", "/account/confirm/finish", {});
        dispatch("waiting", "now create the new passkey.", null, "Step 2 of 2:");
        return result.confirmation;
    } catch (error) {
        if (error && error.name === "NotAllowedError") throw new Error("Not confirmed, no passkey was added. Use a passkey you already have first, the new one comes after that.");
        throw error;
    }
}

async function register(button) {
    // Only the first-admin setup has these fields, the server ignores them elsewhere
    const body = document.getElementById("username")
        ? { username: fieldValue("username"), displayName: fieldValue("displayName"), email: fieldValue("email") }
        : {};
    // On the account page an existing passkey comes first, invites have none yet
    if (button.dataset.confirm === "passkey") body.confirmation = await confirmBeforeAdding();
    const start = await postJson(button.dataset.start, body);
    const options = start.publicKey;
    countdown(options);
    options.challenge = base64UrlToBuffer(options.challenge);
    options.user.id = base64UrlToBuffer(options.user.id);
    (options.excludeCredentials || []).forEach((descriptor) => { descriptor.id = base64UrlToBuffer(descriptor.id); });
    const credential = await navigator.credentials.create({ publicKey: options });
    return postJson(button.dataset.finish, { ceremonyId: start.ceremonyId, label: fieldValue("label"), credential: registrationJson(credential) });
}

function describe(error) {
    // The browser reports a cancelled or timed out dialog as NotAllowedError
    if (error && error.name === "NotAllowedError") return "The passkey dialog was cancelled or timed out.";
    if (error && error.name === "InvalidStateError") return "This passkey is already registered here.";
    return (error && error.message) || "Something went wrong.";
}

const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

async function run(button) {
    if (state.value === "waiting") return;
    button.disabled = true;
    dispatch("waiting", "Confirm on your device.");
    try {
        const result = button.dataset.webauthn === "login" ? await login(button) : await register(button);
        dispatch("success", "Done. One moment…", "ok");
        // The sunrise needs 1.2 s, the page leaves while the orb lifts off
        setTimeout(() => window.location.assign(result.redirect), reducedMotion ? 150 : 1600);
    } catch (error) {
        dispatch("error", describe(error), "error");
        button.disabled = false;
    }
}

// Forms with data-confirm="passkey": the admin confirms with a passkey first, the one-time confirmation goes into
// the hidden field, then the form is sent normally. form.submit() does not fire "submit" again.
async function confirmAndSubmit(form, event) {
    event.preventDefault();
    if (form.dataset.busy === "true") return;
    const line = form.querySelector("[data-message]");
    const show = (text, kind) => { if (line) { line.textContent = text; line.className = "message" + (kind ? " " + kind : ""); } };
    if (!window.PublicKeyCredential) return show("This browser does not support passkeys.", "error");
    form.dataset.busy = "true";
    show("Confirm with your passkey on your device.");
    try {
        const result = await assertion("/account/confirm/start", "/account/confirm/finish", {});
        form.querySelector("input[name=confirmation]").value = result.confirmation;
        show("Confirmed. One moment…", "ok");
        form.submit();
    } catch (error) {
        show(describe(error), "error");
        delete form.dataset.busy;
    }
}

function copy(button) {
    const field = document.getElementById(button.dataset.copy);
    if (!field) return;
    const label = button.querySelector("span");
    const done = () => {
        // A second click while it still says so would keep "Copied" for good
        if (!label || label.textContent === "Copied") return;
        const before = label.textContent;
        label.textContent = "Copied";
        setTimeout(() => { label.textContent = before; }, 2000);
    };
    if (navigator.clipboard && window.isSecureContext) navigator.clipboard.writeText(field.value).then(done, () => field.select());
    else { field.select(); done(); }
}

document.addEventListener("DOMContentLoaded", () => {
    render();
    document.querySelectorAll("[data-copy]").forEach((button) => button.addEventListener("click", () => copy(button)));
    document.querySelectorAll("form[data-confirm=passkey]").forEach((form) => form.addEventListener("submit", (event) => confirmAndSubmit(form, event)));
    const buttons = document.querySelectorAll("[data-webauthn]");
    if (buttons.length === 0) return;
    if (!window.PublicKeyCredential) {
        buttons.forEach((button) => { button.disabled = true; });
        dispatch("error", "This browser does not support passkeys.", "error");
        return;
    }
    buttons.forEach((button) => button.addEventListener("click", () => run(button)));
});
