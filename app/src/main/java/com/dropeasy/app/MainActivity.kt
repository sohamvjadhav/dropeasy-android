package com.dropeasy.app

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraPhotoUri: Uri? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback ?: return@registerForActivityResult
        filePathCallback = null

        if (result.resultCode != RESULT_OK) {
            // If camera was used but result not OK, still try cameraPhotoUri? No, user cancelled
            callback.onReceiveValue(null)
            cameraPhotoUri = null
            return@registerForActivityResult
        }

        val data = result.data
        val results: Array<Uri>? = when {
            data == null || data.data == null && data.clipData == null -> {
                // Possibly camera capture: data is null, use cameraPhotoUri
                cameraPhotoUri?.let { arrayOf(it) }
            }
            data.clipData != null -> {
                val count = data.clipData!!.itemCount
                Array(count) { i -> data.clipData!!.getItemAt(i).uri }
            }
            data.data != null -> {
                arrayOf(data.data!!)
            }
            else -> cameraPhotoUri?.let { arrayOf(it) }
        }

        cameraPhotoUri = null
        callback.onReceiveValue(results)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        swipeRefresh = SwipeRefreshLayout(this).apply {
            setProgressBackgroundColorSchemeColor(0xFF1A1A1A.toInt())
            setColorSchemeColors(0xFFFFFFFF.toInt())
        }

        webView = WebView(this)

        swipeRefresh.addView(
            webView,
            android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(swipeRefresh)

        // Apply window insets for edge-to-edge
        ViewCompat.setOnApplyWindowInsetsListener(swipeRefresh) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(
                left = systemBars.left,
                right = systemBars.right,
                top = systemBars.top,
                bottom = systemBars.bottom
            )
            // Also inset WebView content? We already pad the container; WebView will be inset.
            insets
        }

        setupSwipeRefresh()
        setupWebView()
        setupBackPress()

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            webView.loadUrl(getString(R.string.webview_url))
        }
    }

    private fun setupSwipeRefresh() {
        swipeRefresh.setOnRefreshListener {
            webView.reload()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val settings = webView.settings
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            // Enable algorithmic darkening if needed is handled via WebView feature below
        }

        // Enable debugging in debug builds
        val isDebuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        WebView.setWebContentsDebuggingEnabled(isDebuggable)

        // Optional: force dark mode for #0a0a0a theme on supported WebViews
        // We use dark theme background; WebView content is controlled by website itself.
        // No forced dark to avoid breaking site styling.

        webView.setBackgroundColor(0xFF0A0A0A.toInt())
        swipeRefresh.setBackgroundColor(0xFF0A0A0A.toInt())
        // remove scrollbars — clean like favicon, no clutter
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        webView.overScrollMode = android.view.View.OVER_SCROLL_NEVER
        webView.scrollBarStyle = android.view.View.SCROLLBARS_INSIDE_OVERLAY

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                // Keep dropeasy.pages.dev and http/https inside WebView
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    // Allow WebView to handle it; if it's external we still keep in WebView
                    // Only external schemes launch intent
                    return false
                }
                // Handle mailto, tel, intent etc via external app
                return try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    startActivity(intent)
                    true
                } catch (_: ActivityNotFoundException) {
                    true
                }
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url == null) return false
                if (url.startsWith("http://") || url.startsWith("https://")) return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    true
                } catch (_: ActivityNotFoundException) {
                    true
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                // Keep swipe refresh indicator until page finishes; set refreshing true if not already
                if (!swipeRefresh.isRefreshing) {
                    // Don't force refresh spinner on initial load? We show only if user pulled.
                    // But for better UX, keep it minimal.
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                swipeRefresh.isRefreshing = false
                // hide web content scrollbars too
                view?.evaluateJavascript("(function(){var s=document.createElement('style');s.innerHTML='::-webkit-scrollbar{display:none!important} *{scrollbar-width:none!important;-ms-overflow-style:none!important} html,body{scrollbar-width:none!important}';document.head.appendChild(s);})();", null)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                // Cancel previous callback
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                if (fileChooserParams == null) {
                    filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = null
                    return false
                }

                try {
                    val intent = createFileChooserIntent(fileChooserParams)
                    fileChooserLauncher.launch(intent)
                } catch (e: ActivityNotFoundException) {
                    this@MainActivity.filePathCallback = null
                    filePathCallback?.onReceiveValue(null)
                    Toast.makeText(this@MainActivity, "No app to handle file selection", Toast.LENGTH_SHORT).show()
                    return false
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    filePathCallback?.onReceiveValue(null)
                    return false
                }
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                // Grant all requested resources (camera/mic for WebRTC etc)
                request?.grant(request.resources)
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                // Could update progress bar here if we had one
            }
        }

        webView.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            handleDownload(url, userAgent, contentDisposition, mimeType)
        })
    }

    private fun createFileChooserIntent(params: WebChromeClient.FileChooserParams): Intent {
        val acceptTypes = params.acceptTypes // e.g. ["image/*", "application/pdf"]
        val captureEnabled = params.isCaptureEnabled
        val mode = params.mode // MODE_OPEN or MODE_OPEN_MULTIPLE

        val allowMultiple = mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        val wantsImage = acceptTypes.any { it.contains("image", ignoreCase = true) } || acceptTypes.isEmpty()

        // Build file chooser intent via params.createIntent() when possible for correct MIME handling
        // But we also need to add camera option if image is accepted and not in capture-only mode
        var contentIntent: Intent? = null
        try {
            contentIntent = params.createIntent()
            contentIntent?.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
        } catch (_: Exception) {
            // Fallback
        }

        if (contentIntent == null) {
            contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = when {
                    acceptTypes.size == 1 && acceptTypes[0].isNotEmpty() && !acceptTypes[0].contains("*") -> acceptTypes[0]
                    acceptTypes.isNotEmpty() && acceptTypes[0].isNotEmpty() -> "*/*"
                    else -> "*/*"
                }
                if (acceptTypes.size > 1 || (acceptTypes.isNotEmpty() && acceptTypes[0].contains(","))) {
                    // Provide all mime types
                    putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes)
                }
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
            }
        }

        // Camera handling
        var cameraIntent: Intent? = null
        if (wantsImage && !captureEnabled) {
            // Only offer camera if image/* is accepted and not captureEnabled strict?
            // If captureEnabled true, the site wants camera directly, so we still provide camera.
            // We'll create camera intent regardless when image is wanted.
            cameraIntent = createCameraIntent()
        } else if (captureEnabled && wantsImage) {
            // Capture enabled means prefer camera directly
            cameraIntent = createCameraIntent()
            if (cameraIntent != null) {
                // If captureEnabled, launch camera directly instead of chooser
                // But spec says handle both, so we still offer chooser with camera first
            }
        }

        return if (cameraIntent != null) {
            val chooser = Intent(Intent.ACTION_CHOOSER).apply {
                putExtra(Intent.EXTRA_INTENT, contentIntent)
                putExtra(Intent.EXTRA_TITLE, "Select file")
                putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cameraIntent))
            }
            chooser
        } else {
            Intent.createChooser(contentIntent, "Select file")
        }
    }

    private fun createCameraIntent(): Intent? {
        val captureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        if (captureIntent.resolveActivity(packageManager) == null) return null
        return try {
            val photoFile = createImageFile()
            val photoUri = FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                photoFile
            )
            cameraPhotoUri = photoUri
            captureIntent.putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
            captureIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            captureIntent
        } catch (_: Exception) {
            null
        }
    }

    private fun createImageFile(): File {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "JPEG_${timeStamp}_"
        val storageDir = cacheDir // Use cache to avoid storage permission
        return File.createTempFile(fileName, ".jpg", storageDir)
    }

    private fun handleDownload(url: String, userAgent: String, contentDisposition: String, mimeType: String) {
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            // Try DownloadManager first
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                addRequestHeader("User-Agent", userAgent)
                addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                setDescription("Downloading file...")
                setTitle(fileName)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
            }
            val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(this, "Downloading $fileName", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            // Fallback to view intent
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "No app to handle download", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupBackPress() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    webView.canGoBack() -> webView.goBack()
                    else -> {
                        // Allow system back to finish activity
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        // Cancel file chooser callback to avoid leaks
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        // Properly destroy WebView
        try {
            swipeRefresh.removeView(webView)
            webView.destroy()
        } catch (_: Exception) { }
        super.onDestroy()
    }
}
