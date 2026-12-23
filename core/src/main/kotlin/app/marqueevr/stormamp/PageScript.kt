package app.marqueevr.stormamp

/**
 * Put into each StormAmp page StormLight shows (Quest and PC). It tells StormLight, through [tell] (a script
 * function taking one word), when one of the page's text boxes is in use ("typing" / "done"), and when StormAmp
 * has signed this device out ("signedout"); and types into the text box in use as StormLight's keys are pressed,
 * as a person typing would (the page hears each change): window.marqueeType(text), marqueeErase(),
 * marqueeEnter().
 */
fun stormAmpPageScript(tell: String): String =
    """
    (function () {
      if (window.marqueeType) return;
      const tell = $tell;
      fetch("/api/session", { headers: { "X-PPE": "1" } }).then((r) => r.json())
        .then((s) => { if (s && s.authRequired && !s.loggedIn) tell("signedout"); }).catch(() => {});
      const box = (el) => el && (el.isContentEditable || el.tagName === "TEXTAREA" ||
        (el.tagName === "INPUT" && !/^(button|checkbox|radio|range|color|file|submit|reset|image|hidden)$/i.test(el.type)));
      document.addEventListener("focusin", (e) => { if (box(e.target)) tell("typing"); });
      document.addEventListener("focusout", () => setTimeout(() => { if (!box(document.activeElement)) tell("done"); }, 150));
      const changed = (el) => el.dispatchEvent(new Event("input", { bubbles: true }));
      window.marqueeType = (text) => {
        const el = document.activeElement;
        if (!box(el)) return;
        if (el.isContentEditable) { document.execCommand("insertText", false, text); return; }
        const s = el.selectionStart ?? el.value.length, e = el.selectionEnd ?? el.value.length;
        el.setRangeText(text, s, e, "end");
        changed(el);
      };
      window.marqueeErase = () => {
        const el = document.activeElement;
        if (!box(el)) return;
        if (el.isContentEditable) { document.execCommand("delete"); return; }
        let s = el.selectionStart ?? el.value.length, e = el.selectionEnd ?? el.value.length;
        if (s === e && s > 0) s -= 1;
        el.setRangeText("", s, e, "end");
        changed(el);
      };
      window.marqueeEnter = () => {
        const el = document.activeElement;
        if (!el) return;
        for (const type of ["keydown", "keypress", "keyup"])
          el.dispatchEvent(new KeyboardEvent(type, { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true }));
        if (el.form && el.tagName === "INPUT") el.form.requestSubmit?.();
      };
    })();
    """.trimIndent()

/** A script string literal for [text], to pass to marqueeType. */
fun scriptString(text: String): String =
    buildString {
      append('"')
      for (c in text) {
        when {
          c == '"' -> append("\\\"")
          c == '\\' -> append("\\\\")
          c < ' ' || c == '\u2028' || c == '\u2029' -> append("\\u%04x".format(c.code))
          else -> append(c)
        }
      }
      append('"')
    }
