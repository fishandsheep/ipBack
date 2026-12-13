// ipback — 复制按钮与命令行示例动态填充（无依赖、无追踪、严格 CSP 兼容）
(function () {
  "use strict";

  var statusEl = document.getElementById("copy-status");
  var origin = window.location && window.location.origin ? window.location.origin : "http://localhost:8080";

  // 把命令行模板里的 {origin} 替换成当前访问地址（安全使用 textContent）
  var cmds = document.querySelectorAll("code[data-cmd-template]");
  for (var i = 0; i < cmds.length; i++) {
    var tpl = cmds[i].getAttribute("data-cmd-template") || "";
    cmds[i].textContent = tpl.replace("{origin}", origin);
  }

  function announce(msg) {
    if (statusEl) {
      statusEl.textContent = "";
      statusEl.textContent = msg;
    }
  }

  function copyText(text, cb) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(function () { cb(true); }, function () { cb(fallback(text)); });
    } else {
      cb(fallback(text));
    }
  }

  function bindCopy(button, getText) {
    if (!button) return;
    var label = button.textContent;
    var copiedLabel = button.getAttribute("data-copied") || "✓";
    var timer = null;

    button.addEventListener("click", function () {
      var text = getText();
      copyText(text, function (ok) {
        if (timer) clearTimeout(timer);
        button.classList.toggle("done", ok);
        button.textContent = ok ? "✓ " + copiedLabel : "!";
        if (ok) announce(copiedLabel + ": " + text);
        timer = setTimeout(function () {
          button.classList.remove("done");
          button.textContent = label;
        }, 1400);
      });
    });
  }

  var ipButton = document.getElementById("copy");
  bindCopy(ipButton, function () {
    return ipButton ? (ipButton.getAttribute("data-copy") || "") : "";
  });

  var cmdButtons = document.querySelectorAll("button[data-copy-cmd]");
  for (var j = 0; j < cmdButtons.length; j++) {
    (function (btn) {
      var row = btn.closest(".cmd-row");
      var code = row ? row.querySelector("code.cmd") : null;
      bindCopy(btn, function () {
        return code ? (code.textContent || "") : "";
      });
    })(cmdButtons[j]);
  }

  // 旧浏览器兜底：临时 textarea + execCommand
  function fallback(text) {
    var area = document.createElement("textarea");
    area.value = text;
    area.className = "sr-only";
    document.body.appendChild(area);
    area.select();
    var ok = false;
    try { ok = document.execCommand("copy"); } catch (e) { /* 忽略 */ }
    document.body.removeChild(area);
    return ok;
  }
})();
