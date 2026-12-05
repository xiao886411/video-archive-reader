package com.example.videoarchivereader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.videoarchivereader.databinding.ActivityMainBinding
import com.example.videoarchivereader.databinding.DialogPasswordBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: ResultAdapter

    private val items = mutableListOf<ArchiveResultItem>()
    private var decimals: Int = 1
    private var diffLayout: DiffLayout = DiffLayout.INLINE
    private var importMode: ImportMode = ImportMode.APPEND
    private var isProcessing: Boolean = false

    private val pickFilesLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) {
                processUris(uris)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupRecycler()
        setupControls()
        render()

        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun setupRecycler() {
        adapter = ResultAdapter(
            onCopyItem = { item ->
                val text = ResultFormatter.formatItemText(item, decimals, diffLayout)
                copyToClipboard(text)
            },
            onRemoveItem = { item ->
                items.removeAll { it.id == item.id }
                render()
            }
        )
        binding.rvItems.layoutManager = LinearLayoutManager(this)
        binding.rvItems.adapter = adapter
    }

    private fun setupControls() {
        binding.btnPickFiles.setOnClickListener {
            if (!isProcessing) {
                pickFilesLauncher.launch(arrayOf("*/*"))
            }
        }

        binding.toggleDecimals.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            decimals = if (checkedId == R.id.btnDec2) 2 else 1
            render()
        }

        binding.toggleLayout.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            diffLayout = if (checkedId == R.id.btnLayoutLines) DiffLayout.LINES else DiffLayout.INLINE
            render()
        }

        binding.toggleImportMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            importMode = if (checkedId == R.id.btnModeReplace) ImportMode.REPLACE else ImportMode.APPEND
        }

        binding.btnClear.setOnClickListener {
            items.clear()
            render()
            Toast.makeText(this, "已清空列表", Toast.LENGTH_SHORT).show()
        }

        binding.btnCopyAll.setOnClickListener {
            copyToClipboard(binding.etCopyOutput.text?.toString().orEmpty())
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val uris = mutableListOf<Uri>()

        when (intent.action) {
            Intent.ACTION_VIEW -> {
                intent.data?.let { uris.add(it) }
            }
            Intent.ACTION_SEND -> {
                val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (streamUri != null) {
                    uris.add(streamUri)
                } else {
                    collectClipDataUris(intent, uris)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = IntentCompat.getParcelableArrayListExtra(
                    intent,
                    Intent.EXTRA_STREAM,
                    Uri::class.java
                )
                if (!list.isNullOrEmpty()) {
                    uris.addAll(list)
                } else {
                    collectClipDataUris(intent, uris)
                }
            }
        }

        if (uris.isNotEmpty()) {
            processUris(uris)
        }
    }

    private fun collectClipDataUris(intent: Intent, out: MutableList<Uri>) {
        val clip = intent.clipData ?: return
        for (i in 0 until clip.itemCount) {
            clip.getItemAt(i).uri?.let { out.add(it) }
        }
    }

    private fun processUris(uris: List<Uri>) {
        if (isProcessing) {
            Toast.makeText(this, "正在处理中，请稍候...", Toast.LENGTH_SHORT).show()
            return
        }

        isProcessing = true
        binding.layoutProgress.visibility = View.VISIBLE
        binding.btnPickFiles.isEnabled = false

        if (importMode == ImportMode.REPLACE) {
            items.clear()
            render()
        }

        lifecycleScope.launch {
            try {
                for ((idx, uri) in uris.withIndex()) {
                    val result = processOneUriWithPasswordRetry(uri, idx + 1, uris.size)
                    items.add(result)
                    render()
                }
                Toast.makeText(
                    this@MainActivity,
                    "处理完成，共 ${uris.size} 个文件",
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                isProcessing = false
                binding.layoutProgress.visibility = View.GONE
                binding.btnPickFiles.isEnabled = true
            }
        }
    }

    private suspend fun processOneUriWithPasswordRetry(
        uri: Uri,
        current: Int,
        total: Int
    ): ArchiveResultItem {
        val displayName = withContext(Dispatchers.IO) {
            ArchiveProcessor.resolveDisplayName(this@MainActivity, uri)
        }
        var password: String? = null
        var promptHint = "“$displayName” 带有密码保护，请输入解压密码："

        while (true) {
            try {
                return withContext(Dispatchers.IO) {
                    ArchiveProcessor.processUri(this@MainActivity, uri, password) { status ->
                        runOnUiThread {
                            binding.tvProgress.text = "[$current/$total] $status"
                        }
                    }
                }
            } catch (e: PasswordRequiredException) {
                val entered = askPasswordDialog(promptHint)
                if (entered == null) {
                    return ArchiveResultItem(
                        id = UUID.randomUUID().toString(),
                        rawName = displayName,
                        baseName = ResultFormatter.stripArchiveExt(displayName),
                        extBadge = ResultFormatter.detectExtBadge(displayName),
                        error = "已取消输入解压密码"
                    )
                }
                password = entered
                promptHint = "密码不正确，请重新输入 “$displayName” 的密码："
            }
        }
    }

    private suspend fun askPasswordDialog(hintText: String): String? =
        suspendCancellableCoroutine { cont ->
            val dialogBinding = DialogPasswordBinding.inflate(layoutInflater)
            dialogBinding.tvDialogHint.text = hintText

            val dialog = AlertDialog.Builder(this)
                .setTitle("需要解压密码")
                .setView(dialogBinding.root)
                .setCancelable(false)
                .setNegativeButton("取消") { _, _ ->
                    if (cont.isActive) cont.resume(null)
                }
                .setPositiveButton("确定") { _, _ ->
                    val pwd = dialogBinding.etPassword.text?.toString().orEmpty()
                    if (cont.isActive) cont.resume(pwd)
                }
                .create()

            cont.invokeOnCancellation {
                if (dialog.isShowing) dialog.dismiss()
            }
            dialog.show()
        }

    private fun render() {
        val text = ResultFormatter.buildPanelText(items, decimals, diffLayout)
        binding.etCopyOutput.setText(text)
        binding.tvCountPill.text = "${items.size} 条"
        binding.btnCopyAll.isEnabled = text.isNotBlank()
        binding.tvEmptyState.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        adapter.submit(items, decimals)
    }

    private fun copyToClipboard(text: String) {
        if (text.isBlank()) {
            Toast.makeText(this, "没有可复制的内容", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("视频秒数结果", text))
        Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
    }
}
