package com.clickey.launcher.cli

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.clickey.launcher.R
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

object CliJsSandbox {
    private val json = Json { ignoreUnknownKeys = true }
    private val ioExecutor = Executors.newCachedThreadPool()
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    suspend fun execute(
        context: Context,
        scriptFile: File,
        args: String,
        auth: CliExtensionAuth,
        extDir: File,
        allowedCapabilities: List<String> = emptyList(),
        onOutput: ((String) -> Unit)? = null
    ): String = withContext(Dispatchers.Main) {
        val script = scriptFile.readText()
        withTimeoutOrNull(35_000) {
            suspendCancellableCoroutine { cont ->
                val output = StringBuilder()
                val mainHandler = Handler(Looper.getMainLooper())
                var finished = false
                val activity = (context as? android.app.Activity) ?: com.clickey.launcher.ClicKeyApp.instance?.currentActivity
                val webView = WebView(activity ?: context)
                val container = activity?.window?.decorView?.findViewById<android.view.ViewGroup>(android.R.id.content)
                if (container != null) {
                    webView.alpha = 0.01f
                    container.addView(webView, android.view.ViewGroup.LayoutParams(4, 4))
                }

                fun finish(result: String) {
                    if (finished) return
                    finished = true
                    runCatching { webView.stopLoading() }
                    runCatching { (webView.parent as? android.view.ViewGroup)?.removeView(webView) }
                    runCatching { webView.destroy() }
                    if (cont.isActive) cont.resumeWith(Result.success(result))
                }

                val bridge = object {
                    @JavascriptInterface
                    fun print(text: String) {
                        synchronized(output) {
                            if (output.length < 8000) output.append(text).append('\n')
                        }
                        if (text.isNotBlank()) onOutput?.invoke(text)
                    }

                    @JavascriptInterface
                    fun done() {
                        mainHandler.post {
                            val text = synchronized(output) { output.toString().trim() }
                            finish(text.ifBlank { context.getString(R.string.rt_js_no_output) })
                        }
                    }

                    @JavascriptInterface
                    fun readFile(path: String): String = runCatching {
                        val f = File(extDir, path).canonicalFile
                        if (!f.path.startsWith(extDir.canonicalPath)) return "Error: path outside sandbox"
                        f.readText()
                    }.getOrElse { "Error: ${it.message}" }

                    @JavascriptInterface
                    fun writeFile(path: String, content: String): Boolean = runCatching {
                        val f = File(extDir, path).canonicalFile
                        require(f.path.startsWith(extDir.canonicalPath))
                        f.parentFile?.mkdirs()
                        f.writeText(content)
                        true
                    }.getOrDefault(false)

                    @JavascriptInterface
                    fun http(requestJson: String, callbackId: String) {
                        ioExecutor.execute {
                            val (status, body) = runCatching {
                                val obj = json.parseToJsonElement(requestJson).jsonObject
                                val url = obj["url"]?.jsonPrimitive?.content ?: error("missing url")
                                val method = obj["method"]?.jsonPrimitive?.content?.uppercase() ?: "GET"
                                val headers = obj["headers"] as? JsonObject
                                val builder = Request.Builder().url(url)
                                headers?.forEach { (k, v) -> builder.header(k, v.jsonPrimitive.content) }
                                val bodyText = obj["body"]?.jsonPrimitive?.content
                                val rb = bodyText?.toRequestBody("application/json; charset=utf-8".toMediaType())
                                builder.method(method, if (method in listOf("POST", "PUT", "PATCH")) rb ?: "".toRequestBody(null) else null)
                                http.newCall(builder.build()).execute().use { resp ->
                                    resp.code to resp.body?.string().orEmpty()
                                }
                            }.getOrElse { -1 to (it.message ?: "network error") }
                            val payload = buildJsonObject {
                                put("status", status)
                                put("body", body)
                            }.toString()
                            mainHandler.post {
                                if (!finished) {
                                    webView.evaluateJavascript(
                                        "window.__onHttp(${json.encodeToString(kotlinx.serialization.serializer<String>(), callbackId)}, ${json.encodeToString(kotlinx.serialization.serializer<String>(), payload)});",
                                        null
                                    )
                                }
                            }
                        }
                    }
                }

                cont.invokeOnCancellation { mainHandler.post { finish(context.getString(R.string.rt_js_cancelled)) } }

                webView.settings.javaScriptEnabled = true
                webView.settings.domStorageEnabled = true
                webView.settings.allowFileAccess = false
                webView.settings.allowContentAccess = false
                webView.addJavascriptInterface(bridge, "__host")

                val bootstrap = """
                    (function() {
                      const pending = {};
                      let seq = 0;
                      window.__onHttp = function(id, payloadStr) {
                        const p = pending[id];
                        if (!p) return;
                        delete pending[id];
                        const data = JSON.parse(payloadStr);
                        if (data.status < 0) p.reject(new Error(data.body));
                        else p.resolve({ status: data.status, text: async () => data.body, json: async () => JSON.parse(data.body) });
                      };
                      const grantedCaps = ${json.encodeToString(kotlinx.serialization.serializer<List<String>>(), allowedCapabilities)};
                      const clickey = {
                        args: ${json.encodeToString(kotlinx.serialization.serializer<String>(), args)},
                        apiKey: ${json.encodeToString(kotlinx.serialization.serializer<String>(), auth.apiKey)},
                        authMode: ${json.encodeToString(kotlinx.serialization.serializer<String>(), auth.mode.name)},
                        capabilities: grantedCaps,
                        can: (name) => grantedCaps.includes(String(name).toUpperCase()),
                        print: (s) => __host.print(String(s)),
                        readFile: (p) => __host.readFile(String(p)),
                        writeFile: (p, c) => __host.writeFile(String(p), String(c)),
                        fetch: (url, opts = {}) => new Promise((resolve, reject) => {
                          const id = 'r' + (++seq);
                          pending[id] = { resolve, reject };
                          __host.http(JSON.stringify({ url, method: opts.method || 'GET', headers: opts.headers || {}, body: opts.body || null }), id);
                        })
                      };
                      window.clickey = clickey;
                      window.console = { log: (...a) => clickey.print(a.join(' ')), error: (...a) => clickey.print(a.join(' ')) };
                    })();
                """.trimIndent()

                val runner = """
                    (async () => {
                      try {
                        const fn = new Function('clickey', 'args', 'apiKey', '"use strict"; return (async () => {\n' +
                          ${json.encodeToString(kotlinx.serialization.serializer<String>(), script)} + '\n})();');
                        const ret = await fn(window.clickey, window.clickey.args, window.clickey.apiKey);
                        if (ret !== undefined && ret !== null) window.clickey.print(String(ret));
                      } catch (e) {
                        window.clickey.print('JS Error: ' + (e && e.stack ? e.stack : String(e)));
                      } finally {
                        window.clickey && __host.done();
                      }
                    })();
                """.trimIndent()

                mainHandler.postDelayed({
                    finish(
                        synchronized(output) { output.toString().trim() }
                            .ifBlank { context.getString(R.string.rt_js_timeout_30) }
                    )
                }, 30_000)
                webView.loadDataWithBaseURL("https://localhost/", "<html><head><meta name='viewport' content='width=device-width'></head><body></body></html>", "text/html", "utf-8", null)
                webView.evaluateJavascript(bootstrap) {
                    webView.evaluateJavascript(runner, null)
                }
            }
        } ?: context.getString(R.string.rt_js_timeout_35)
    }
}
