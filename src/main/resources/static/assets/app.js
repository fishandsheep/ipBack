// ipback — 复制按钮（无依赖、无追踪）
(function () {
  "use strict";
  var button = document.getElementById("copy");
  if (!button) return;
  var label = button.textContent;

  button.addEventListener("click", function () {
    var text = button.getAttribute("data-copy") || "";
    function done(ok) {
      button.classList.toggle("done", ok);
      button.textContent = ok ? "✓" : "!";
      setTimeout(function () {
        button.classList.remove("done");
        button.textContent = label;
      }, 1400);
    }
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(function () { done(true); }, function () { done(fallback(text)); });
    } else {
      done(fallback(text));
    }
  });

  // 旧浏览器兜底：临时 textarea + execCommand
  function fallback(text) {
    var area = document.createElement("textarea");
    area.value = text;
    area.style.position = "fixed";
    area.style.opacity = "0";
    document.body.appendChild(area);
    area.select();
    var ok = false;
    try { ok = document.execCommand("copy"); } catch (e) { /* 忽略 */ }
    document.body.removeChild(area);
    return ok;
  }
})();
