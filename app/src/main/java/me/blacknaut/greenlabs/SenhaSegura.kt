package me.blacknaut.greenlabs

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object SenhaSegura {
    private const val ALIAS = "greenlabs.senha.v1"
    private val fila = Executors.newSingleThreadExecutor()

    fun instalar(view: WebView, origem: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        val arquivo = AtomicFile(File(view.context.noBackupFilesDir, "senha.v1"))
        WebViewCompat.addWebMessageListener(view, "senhaAndroid", setOf(origem)) { _, mensagem, fonte, principal, resposta ->
            if (!principal || fonte.toString().trimEnd('/') != origem) return@addWebMessageListener
            val dados = mensagem.data ?: return@addWebMessageListener
            if (dados.length > 65536) return@addWebMessageListener
            fila.execute {
                val resultado = JSONObject()
                try {
                    val pedido = JSONObject(dados)
                    resultado.put("id", pedido.getInt("id"))
                    val valor = if (pedido.has("senha")) pedido.getString("senha") else null
                    resultado.put("valor", acessar(arquivo, valor))
                } catch (_: Exception) {
                    resultado.put("erro", true)
                }
                view.post {
                    if (view.isAttachedToWindow) resposta.postMessage(resultado.toString())
                }
            }
        }
    }

    private fun chave(criar: Boolean): SecretKey {
        val cofre = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val atual = cofre.getKey(ALIAS, null) as? SecretKey
        if (atual != null) return atual
        check(criar)
        val usos = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val gerador = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gerador.init(KeyGenParameterSpec.Builder(ALIAS, usos)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return gerador.generateKey()
    }

    private fun acessar(arquivo: AtomicFile, valor: String?): String {
        if (valor == "") {
            arquivo.delete()
            check(!arquivo.baseFile.exists())
            val cofre = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (cofre.containsAlias(ALIAS)) cofre.deleteEntry(ALIAS)
            return ""
        }
        val cifra = Cipher.getInstance("AES/GCM/NoPadding")
        if (valor == null) {
            val dados = try {
                arquivo.readFully()
            } catch (e: java.io.FileNotFoundException) {
                if (arquivo.baseFile.exists()) throw e
                return ""
            }
            require(dados.size >= 28)
            cifra.init(Cipher.DECRYPT_MODE, chave(false), GCMParameterSpec(128, dados, 0, 12))
            return String(cifra.doFinal(dados, 12, dados.size - 12), Charsets.UTF_8)
        }
        require(valor.length <= 8192)
        cifra.init(Cipher.ENCRYPT_MODE, chave(true))
        check(cifra.iv.size == 12)
        val dados = cifra.iv + cifra.doFinal(valor.toByteArray(Charsets.UTF_8))
        val saida = arquivo.startWrite()
        try {
            saida.write(dados)
            arquivo.finishWrite(saida)
        } catch (e: Exception) {
            arquivo.failWrite(saida)
            throw e
        }
        check(acessar(arquivo, null) == valor)
        return ""
    }
}
