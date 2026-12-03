// The only script PolarSystems sites load. No dependencies, no inline code. It runs the browser side of a passkey
// ceremony and then submits an ordinary form, so everything is checked on the server.
//
// A form with data-webauthn="create" or "get" and data-options-url="/path":
//   1. POSTs to the options URL (CSRF token from the form's hidden _csrf field in the X-CSRF-Token header);
//   2. calls navigator.credentials.create or get with the options;
//   3. writes the challenge id and the result as JSON into the form's hidden fields and submits it.
// Elements with the hidden attribute inside the form stay hidden unless the browser has passkeys.
(function () {
  "use strict";

  function toBuffer(text) {
    var base64 = text.replace(/-/g, "+").replace(/_/g, "/");
    while (base64.length % 4) base64 += "=";
    var raw = atob(base64);
    var bytes = new Uint8Array(raw.length);
    for (var i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
    return bytes.buffer;
  }

  function toText(buffer) {
    var bytes = new Uint8Array(buffer);
    var raw = "";
    for (var i = 0; i < bytes.length; i++) raw += String.fromCharCode(bytes[i]);
    return btoa(raw).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
  }

  function descriptors(list) {
    return (list || []).map(function (item) {
      return { type: item.type, id: toBuffer(item.id), transports: item.transports };
    });
  }

  function creationOptions(o) {
    o.challenge = toBuffer(o.challenge);
    o.user.id = toBuffer(o.user.id);
    o.excludeCredentials = descriptors(o.excludeCredentials);
    return o;
  }

  function requestOptions(o) {
    o.challenge = toBuffer(o.challenge);
    o.allowCredentials = descriptors(o.allowCredentials);
    return o;
  }

  function creationResult(credential) {
    var r = credential.response;
    return {
      id: credential.id,
      rawId: toText(credential.rawId),
      type: credential.type,
      response: {
        clientDataJSON: toText(r.clientDataJSON),
        attestationObject: toText(r.attestationObject),
        transports: r.getTransports ? r.getTransports() : []
      },
      clientExtensionResults: {}
    };
  }

  function requestResult(credential) {
    var r = credential.response;
    return {
      id: credential.id,
      rawId: toText(credential.rawId),
      type: credential.type,
      response: {
        clientDataJSON: toText(r.clientDataJSON),
        authenticatorData: toText(r.authenticatorData),
        signature: toText(r.signature),
        userHandle: r.userHandle ? toText(r.userHandle) : null
      },
      clientExtensionResults: {}
    };
  }

  function showError(form) {
    var note = form.querySelector("[data-webauthn-error]");
    if (!note) {
      note = document.createElement("p");
      note.className = "field-error";
      note.setAttribute("role", "alert");
      note.setAttribute("data-webauthn-error", "");
      form.insertBefore(note, form.firstChild);
    }
    note.textContent = form.dataset.error || "";
  }

  async function run(form) {
    var create = form.dataset.webauthn === "create";
    var response = await fetch(form.dataset.optionsUrl, {
      method: "POST",
      credentials: "same-origin",
      headers: { "X-CSRF-Token": form.elements._csrf.value }
    });
    if (!response.ok) throw new Error("options");
    var body = await response.json();
    var credential = create
      ? await navigator.credentials.create({ publicKey: creationOptions(body.publicKey) })
      : await navigator.credentials.get({ publicKey: requestOptions(body.publicKey) });
    form.elements.challenge_id.value = body.challengeId;
    form.elements.credential.value = JSON.stringify(create ? creationResult(credential) : requestResult(credential));
    form.submit();
  }

  function setup(form) {
    var busy = false;
    form.addEventListener("submit", function (event) {
      if (form.elements.credential.value) return;
      event.preventDefault();
      if (busy) return;
      busy = true;
      run(form).catch(function () {
        busy = false;
        showError(form);
      });
    });
    Array.prototype.forEach.call(form.querySelectorAll("[hidden]"), function (element) {
      element.hidden = false;
    });
  }

  if (window.PublicKeyCredential) {
    Array.prototype.forEach.call(document.querySelectorAll("form[data-webauthn]"), setup);
  }
})();
