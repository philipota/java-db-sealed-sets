(function () {
  "use strict";

  const TOOLBAR = "mermaid-toolbar";
  const SELECTOR = "pre.mermaid-source";
  const MERMAID_CDN = "https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.min.js";

  async function copyText(text) {
    if (navigator.clipboard && window.isSecureContext) {
      try { await navigator.clipboard.writeText(text); return; } catch (e) { /* fallback */ }
    }
    const ta = document.createElement("textarea");
    ta.value = text;
    ta.style.position = "fixed";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.select();
    try { document.execCommand("copy"); } finally { ta.remove(); }
  }

  function download(blob, name) {
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url; a.download = name;
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(function () { URL.revokeObjectURL(url); }, 1000);
  }

  function svgText(svg) {
    const clone = svg.cloneNode(true);
    clone.setAttribute("xmlns", "http://www.w3.org/2000/svg");
    return new XMLSerializer().serializeToString(clone);
  }

  async function svgToPng(svg) {
    const data = svgText(svg);
    const url = "data:image/svg+xml;charset=utf-8," + encodeURIComponent(data);
    const img = new Image();
    await new Promise(function (resolve, reject) { img.onload = resolve; img.onerror = reject; img.src = url; });
    const vb = svg.viewBox && svg.viewBox.baseVal;
    const w = (vb && vb.width) || svg.clientWidth || 1200;
    const h = (vb && vb.height) || svg.clientHeight || 800;
    const scale = 2;
    const canvas = document.createElement("canvas");
    canvas.width = Math.max(1, Math.round(w * scale));
    canvas.height = Math.max(1, Math.round(h * scale));
    const ctx = canvas.getContext("2d");
    ctx.fillStyle = "#ffffff";
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
    return new Promise(function (resolve) { canvas.toBlob(resolve, "image/png"); });
  }

  function nameFor(el, index, ext) {
    let node = el.previousElementSibling;
    while (node && !/^H[1-6]$/.test(node.tagName)) node = node.previousElementSibling;
    const title = node ? node.textContent.trim() : "";
    const slug = (title || ("diagram-" + (index + 1)))
      .toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "");
    return (slug || ("diagram-" + (index + 1))) + "." + ext;
  }

  function openModal(svg) {
    const overlay = document.createElement("div");
    overlay.className = "mermaid-modal";
    const close = document.createElement("button");
    close.className = "mermaid-modal-close";
    close.type = "button";
    close.setAttribute("aria-label", "Close");
    close.textContent = "×";
    const canvas = document.createElement("div");
    canvas.className = "mermaid-modal-canvas";
    const clone = svg.cloneNode(true);
    clone.removeAttribute("style");
    clone.style.width = "100%";
    clone.style.height = "100%";
    canvas.appendChild(clone);
    overlay.appendChild(close);
    overlay.appendChild(canvas);
    document.body.appendChild(overlay);
    function hide() {
      overlay.remove();
      document.removeEventListener("keydown", onKey);
    }
    function onKey(e) { if (e.key === "Escape") hide(); }
    overlay.addEventListener("click", function (e) {
      if (e.target === overlay || e.target === close) hide();
    });
    document.addEventListener("keydown", onKey);
    if (window.svgPanZoom) {
      try {
        window.svgPanZoom(clone, {
          controlIconsEnabled: true, fit: true, center: true, minZoom: 0.2, maxZoom: 20
        });
      } catch (e) { /* zoom optional */ }
    }
  }

  function attach(el, index) {
    if (el.dataset.mermaidReady === "1") return;
    const svg = el.querySelector("svg");
    if (!svg) return;
    el.dataset.mermaidReady = "1";

    const bar = document.createElement("div");
    bar.className = TOOLBAR;
    bar.innerHTML =
      '<button type="button" data-action="expand">Expand</button>' +
      '<button type="button" data-action="copy">Copy source</button>' +
      '<button type="button" data-action="svg">SVG</button>' +
      '<button type="button" data-action="png">PNG</button>';
    el.parentNode.insertBefore(bar, el);

    bar.addEventListener("click", async function (e) {
      const btn = e.target.closest("button[data-action]");
      if (!btn) return;
      const action = btn.dataset.action;
      try {
        if (action === "expand") openModal(svg);
        else if (action === "copy") await copyText(el.dataset.mermaidSource || "");
        else if (action === "svg") download(new Blob([svgText(svg)], { type: "image/svg+xml" }), nameFor(el, index, "svg"));
        else if (action === "png") {
          const blob = await svgToPng(svg);
          if (blob) download(blob, nameFor(el, index, "png"));
        }
      } catch (err) {
        console.error("Mermaid toolbar action failed", err);
      }
    });
  }

  function waitFor(fn, attempts, ms) {
    return new Promise(function (resolve) {
      let n = 0;
      const t = setInterval(function () {
        const v = fn();
        if (v || ++n >= attempts) { clearInterval(t); resolve(v || null); }
      }, ms);
    });
  }

  function loadMermaid() {
    if (window.mermaid) return Promise.resolve(window.mermaid);
    return new Promise(function (resolve, reject) {
      const script = document.createElement("script");
      script.src = MERMAID_CDN;
      script.async = true;
      script.onload = function () { resolve(window.mermaid || null); };
      script.onerror = function () { reject(new Error("Failed to load Mermaid from " + MERMAID_CDN)); };
      document.head.appendChild(script);
    });
  }

  async function init() {
    const blocks = Array.prototype.slice.call(document.querySelectorAll(SELECTOR))
      .filter(function (el) { return el.dataset.mermaidReady !== "1"; });
    if (!blocks.length) return;

    // Material for MkDocs replaces every pre.mermaid with a div whose rendered
    // SVG lives in a closed shadow root. Rendering ourselves from a distinct
    // fence class keeps the SVG in the light DOM so the toolbar can use it.
    blocks.forEach(function (el) {
      if (!el.dataset.mermaidSource) el.dataset.mermaidSource = (el.textContent || "").trim();
      // Mermaid.run() reads innerHTML, not textContent: drop the <code> wrapper
      // emitted by the fenced-code extension so the parser sees only the diagram.
      el.textContent = el.dataset.mermaidSource;
      el.classList.add("mermaid");
    });

    let mermaid = window.mermaid;
    if (!mermaid) {
      try { mermaid = await loadMermaid(); } catch (err) { console.error(err); return; }
    }
    mermaid = mermaid || await waitFor(function () { return window.mermaid; }, 100, 50);
    if (!mermaid) return;

    try {
      mermaid.initialize({ startOnLoad: false, securityLevel: "loose" });
      await mermaid.run({ nodes: blocks, suppressErrors: true });
    } catch (e) {
      console.error("Mermaid render failed", e);
    }
    blocks.forEach(attach);
  }

  let running = false;
  let rerun = false;

  // Material emits document$ on every navigation, and DOMContentLoaded can fire
  // around the same time. Serialize init() so two runs never feed the same
  // already-rendered SVG back into Mermaid ("Syntax error in text").
  async function schedule() {
    if (running) {
      rerun = true;
      return;
    }
    running = true;
    try {
      await new Promise(function (resolve) { setTimeout(resolve, 0); });
      await init();
    } catch (err) {
      console.error("Mermaid init failed", err);
    } finally {
      running = false;
      if (rerun) {
        rerun = false;
        schedule();
      }
    }
  }

  if (window.document$ && typeof window.document$.subscribe === "function") {
    window.document$.subscribe(schedule);
  }
  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", schedule);
  } else {
    schedule();
  }
})();
