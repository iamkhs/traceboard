try {
  var t = localStorage.getItem("traceboard_theme");
  if (t === "dark" || t === "light") {
    document.documentElement.dataset.theme = t;
  }
} catch (e) {}
