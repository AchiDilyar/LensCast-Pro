package com.opencode.multilensipcam

/** An OBS browser source must never show dashboard controls, even before the first frame. */
object WebCleanFeedPage {
    val html = """
        <!doctype html>
        <html>
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width, initial-scale=1">
          <title>LensCast Pro</title>
          <style>
            html, body, img { width: 100%; height: 100%; margin: 0; background: black; overflow: hidden; }
            img { display: block; object-fit: contain; visibility: hidden; }
          </style>
        </head>
        <body>
          <img alt="" draggable="false">
          <script>
            const feed = document.querySelector('img');
            let session = null;
            feed.onload = () => { feed.style.visibility = 'visible'; };
            // After a graceful multipart close Chromium may keep the last JPEG without
            // dispatching an error. Check the session even if the image still looks valid.
            async function refresh() {
              const controller = new AbortController();
              const timeout = setTimeout(() => controller.abort(), 4000);
              try {
                const response = await fetch('/api/state', {cache: 'no-store', signal: controller.signal});
                if (!response.ok) throw new Error();
                const state = await response.json();
                const next = state.streaming ? state.previewSession : null;
                if (next == null) {
                  feed.style.visibility = 'hidden';
                  feed.removeAttribute('src');
                } else if (next !== session || (feed.complete && !feed.naturalWidth)) {
                  feed.src = '/video?clean=' + Date.now();
                }
                session = next;
              } catch (_) {
                session = null;
              } finally {
                clearTimeout(timeout);
                setTimeout(refresh, 1000);
              }
            }
            document.ondblclick = () => {
              if (document.fullscreenElement) document.exitFullscreen();
              else if (document.fullscreenEnabled) document.documentElement.requestFullscreen();
            };
            refresh();
          </script>
        </body>
        </html>
    """.trimIndent()
}
