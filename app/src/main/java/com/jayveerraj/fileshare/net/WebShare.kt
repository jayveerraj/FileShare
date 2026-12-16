package com.jayveerraj.fileshare.net

import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.security.MessageDigest

/** A file offered to browsers. [open] returns its content from [offset] on. */
interface SharedFile {
    val id: String
    val name: String
    val size: Long
    val mimeType: String
    fun open(offset: Long): InputStream
}

internal sealed class ByteRange {
    object Full : ByteRange()
    data class Part(val start: Long, val end: Long) : ByteRange()
    object Unsatisfiable : ByteRange()

    companion object {
        /** A single `Range: bytes=...` value; anything else gets the whole file, as HTTP allows. */
        fun parse(header: String?, size: Long): ByteRange {
            val spec = header?.trim()?.takeIf { it.startsWith("bytes=", ignoreCase = true) }?.substring(6)?.trim() ?: return Full
            if (spec.contains(',')) return Full
            val dash = spec.indexOf('-')
            if (dash < 0) return Full
            val first = spec.substring(0, dash).trim()
            val last = spec.substring(dash + 1).trim()
            return when {
                first.isEmpty() -> {
                    val suffix = last.toLongOrNull() ?: return Full
                    if (suffix <= 0 || size == 0L) Unsatisfiable else Part(maxOf(0, size - suffix), size - 1)
                }
                else -> {
                    val start = first.toLongOrNull() ?: return Full
                    val end = if (last.isEmpty()) size - 1 else (last.toLongOrNull() ?: return Full).coerceAtMost(size - 1)
                    if (start >= size || start > end) Unsatisfiable else Part(start, end)
                }
            }
        }
    }
}

/**
 * "Browser link": a page any phone or computer on the network can open, without installing
 * anything, to download the shared files or upload files to this phone. Plain HTTP, because
 * browsers reject self-signed certificates (like LocalSend's web share); every request needs
 * the random [token] from the link, and uploads still need Accept on this phone.
 */
class WebShare(
    private val token: String,
    private val alias: () -> String,
    private val files: () -> List<SharedFile>,
    private val receiver: LocalSendServer,
    private val onServed: (Long) -> Unit = {},
) {
    fun handle(request: HttpRequest): HttpResponse {
        if (!validToken(request.query["k"])) {
            return HttpResponse.html(403, page("Link expired", "<p>This link no longer works. Scan the QR code on the phone again.</p>"))
        }
        val api = LocalSend.API
        return when {
            request.path == "/" && (request.method == "GET" || request.method == "HEAD") -> HttpResponse.html(200, mainPage())
            request.path.startsWith("/d/") && (request.method == "GET" || request.method == "HEAD") -> download(request)
            request.method == "POST" && request.path in setOf("$api/prepare-upload", "$api/upload", "$api/cancel") -> receiver.handle(request)
            else -> HttpResponse.text(404, "Not found")
        }
    }

    private fun validToken(given: String?) =
        given != null && MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))

    private fun download(request: HttpRequest): HttpResponse {
        val id = request.path.removePrefix("/d/").substringBefore('/')
        val file = files().firstOrNull { it.id == id } ?: return HttpResponse.text(404, "This file is no longer shared")
        val common = mapOf(
            "Accept-Ranges" to "bytes",
            "Content-Disposition" to contentDisposition(file.name),
            "Cache-Control" to "no-store",
            "X-Content-Type-Options" to "nosniff",
        )
        val (status, start, length, extra) = when (val range = ByteRange.parse(request.headers["range"], file.size)) {
            ByteRange.Full -> Quad(200, 0L, file.size, emptyMap())
            is ByteRange.Part -> Quad(206, range.start, range.end - range.start + 1, mapOf("Content-Range" to "bytes ${range.start}-${range.end}/${file.size}"))
            ByteRange.Unsatisfiable -> return HttpResponse(416, headers = common + ("Content-Range" to "bytes */${file.size}"))
        }
        return HttpResponse(
            status = status,
            contentType = safeType(file.mimeType),
            headers = common + extra,
            streamLength = length,
            writer = { out -> copy(file, start, length, out) },
        )
    }

    private data class Quad(val status: Int, val start: Long, val length: Long, val headers: Map<String, String>)

    private fun copy(file: SharedFile, start: Long, length: Long, out: OutputStream) {
        file.open(start).use { input ->
            val buffer = ByteArray(HttpServer.BUFFER_SIZE)
            var left = length
            var unreported = 0L
            try {
                while (left > 0) {
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (n < 0) throw java.io.IOException("The file is shorter than its size")
                    out.write(buffer, 0, n)
                    left -= n
                    unreported += n
                    if (unreported >= REPORT_STEP) {
                        onServed(unreported)
                        unreported = 0
                    }
                }
            } finally {
                if (unreported > 0) onServed(unreported)
            }
        }
    }

    private fun mainPage(): String {
        val shared = files()
        val name = escape(alias())
        val list = if (shared.isEmpty()) {
            "<p class=\"muted\">No files are shared right now.</p>"
        } else {
            shared.joinToString("") { file ->
                val href = "/d/${encode(file.id)}/${encode(file.name)}?k=${encode(token)}"
                "<a class=\"file\" href=\"${escape(href)}\" download><span>${escape(file.name)}</span><span class=\"size\">${sizeText(file.size)}</span></a>"
            } + "<p class=\"muted\">Tap a file to download it. If the Wi-Fi drops, the browser can resume the download.</p>"
        }
        return page(
            "FileShare · $name",
            """
            <section><h2>Download from $name</h2>$list</section>
            <section><h2>Send to $name</h2>
            <input type="file" id="pick" multiple hidden><label for="pick" class="button">Choose files</label>
            <p id="status" class="muted">The phone asks before accepting anything.</p>
            <progress id="bar" max="1" value="0" hidden></progress></section>
            <script>$SCRIPT</script>
            """.trimIndent(),
        )
    }

    private fun page(title: String, body: String) = """
        <!doctype html><html lang="en"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>$title</title><style>$STYLE</style></head>
        <body><h1>$title</h1>$body</body></html>
    """.trimIndent()

    companion object {
        private const val REPORT_STEP = 1024 * 1024L

        fun escape(text: String) = buildString {
            for (c in text) {
                when (c) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(c)
                }
            }
        }

        private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

        /** An ASCII fallback plus the exact UTF-8 name (RFC 6266). */
        internal fun contentDisposition(name: String): String {
            val ascii = name.map { if (it.code in 0x20..0x7E && it != '"' && it != '\\') it else '_' }.joinToString("")
            return "attachment; filename=\"$ascii\"; filename*=UTF-8''${encode(name)}"
        }

        /** Types a browser could run as a page are sent as plain downloads. */
        private fun safeType(type: String): String {
            val lower = type.lowercase()
            val risky = listOf("html", "xml", "javascript", "svg", "xhtml", "ecmascript")
            return if (!Regex("^[\\w.+-]+/[\\w.+-]+$").matches(type) || risky.any { lower.contains(it) }) "application/octet-stream" else type
        }

        private fun sizeText(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val units = listOf("KB", "MB", "GB", "TB")
            var value = bytes / 1024.0
            var unit = 0
            while (value >= 1024 && unit < units.size - 1) {
                value /= 1024
                unit++
            }
            return String.format(java.util.Locale.US, if (value < 10) "%.1f %s" else "%.0f %s", value, units[unit])
        }

        private val STYLE = """
            :root{color-scheme:light dark;--a:#1565c0}
            body{font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;margin:0 auto;padding:16px;max-width:640px;line-height:1.4}
            h1{font-size:1.4em}h2{font-size:1.1em}
            section{border:1px solid #8885;border-radius:12px;padding:4px 16px 16px;margin:16px 0}
            a.file{display:flex;justify-content:space-between;gap:12px;padding:12px 0;border-bottom:1px solid #8884;color:var(--a);text-decoration:none}
            a.file span:first-child{overflow-wrap:anywhere}.size{opacity:.7;white-space:nowrap;color:CanvasText}
            .button{background:var(--a);color:#fff;border-radius:20px;padding:10px 20px;display:inline-block;cursor:pointer}
            .muted{opacity:.75;font-size:.9em}progress{width:100%;height:12px}
            @media (prefers-color-scheme:dark){:root{--a:#9ecaff}.button{color:#00244a}}
        """.trimIndent()

        // Uploads use the LocalSend upload API, so they go through the same Accept prompt as other devices.
        private val SCRIPT = """
            (function(){
            var k=new URLSearchParams(location.search).get('k')||'',api='/api/localsend/v2/';
            var pick=document.getElementById('pick'),status=document.getElementById('status'),bar=document.getElementById('bar');
            function say(t){status.textContent=t}
            function size(b){var u=['B','KB','MB','GB','TB'],i=0;while(b>=1024&&i<4){b/=1024;i++}return (i?b.toFixed(b<10?1:0):b)+' '+u[i]}
            function os(){var a=navigator.userAgent;return /iPhone|iPad|iPod/.test(a)?'iPhone':/Android/.test(a)?'Android':/Macintosh/.test(a)?'Mac':/Windows/.test(a)?'Windows':/Linux/.test(a)?'Linux':'device'}
            var me=Math.random().toString(36).slice(2)+Date.now().toString(36);
            function q(o){return Object.keys(o).map(function(n){return n+'='+encodeURIComponent(o[n])}).join('&')}
            function send(url,file,done,total){return new Promise(function(ok,fail){
              var x=new XMLHttpRequest();x.open('POST',url);
              x.upload.onprogress=function(e){bar.value=(done+e.loaded)/Math.max(total,1);say('Sending '+file.name+' · '+size(done+e.loaded)+' of '+size(total))};
              x.onload=function(){x.status==200?ok():fail(x.status)};x.onerror=function(){fail(0)};x.send(file)})}
            pick.onchange=async function(){
              var files=Array.prototype.slice.call(pick.files);pick.value='';if(!files.length)return;
              var list={},total=0;
              files.forEach(function(f,i){list['f'+i]={id:'f'+i,fileName:f.name,size:f.size,fileType:f.type||'application/octet-stream'};total+=f.size});
              var info={alias:'Browser ('+os()+')',version:'2.1',deviceModel:os(),deviceType:'web',fingerprint:me,port:0,protocol:'http',download:false};
              say('Waiting for the phone to accept…');bar.hidden=false;bar.removeAttribute('value');
              try{
                var r=await fetch(api+'prepare-upload?'+q({k:k}),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({info:info,files:list})});
                if(r.status==204){say('Nothing to send.');bar.hidden=true;return}
                if(r.status==403){say('Declined on the phone. FileShare must be open on its screen.');bar.hidden=true;return}
                if(r.status==409){say('The phone is busy with another transfer. Try again shortly.');bar.hidden=true;return}
                if(!r.ok)throw r.status;
                var s=await r.json(),done=0;bar.value=0;
                for(var i=0;i<files.length;i++){var t=s.files['f'+i];if(!t)continue;
                  await send(api+'upload?'+q({k:k,sessionId:s.sessionId,fileId:'f'+i,token:t}),files[i],done,total);done+=files[i].size}
                bar.value=1;say(files.length==1?'Sent 1 file.':'Sent '+files.length+' files.');
              }catch(e){say('Sending failed. Check that both devices are on the same Wi-Fi and try again.');bar.hidden=true}
            };
            })();
        """.trimIndent()
    }
}
