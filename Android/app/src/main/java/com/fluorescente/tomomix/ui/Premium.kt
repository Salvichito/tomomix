package com.fluorescente.tomomix.ui

import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.core.tr
import android.util.AtomicFile
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import com.fluorescente.tomomix.BuildConfig
import com.fluorescente.tomomix.TomomixApp
import com.fluorescente.tomomix.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlin.coroutines.resume

object Premium {
    private const val PRODUCT_ID = "tomomix_premium"

    // App-specific public key from Play Console → Monetization setup → Licensing.
    private const val LICENSING_KEY =
        "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAodesEYM9Bdwc6e6EUgIWZyJLNQCsZzN5o3z2cEgO7gJ5cYW5oq" +
        "rBCyMeu4z+0lmni0rUTPjBkvZzZqYA0vHlp6d+LPiMoIWgtXIUh1oGpbLSWW+4aEXhDFfiAzEaQKTZc1ukJQC69+dAue" +
        "XiIURbO02VgNM0GOxhm4/u4dTU6vHzyiJu8nFgdB/SQo3ihfbqXX3pRQMAGJR20v/SrNayTNSaheLFlKUUf9On0E7CkI" +
        "yBueKG1nunmhpDrgnF2yANkGfVoeavkrGS2xQm4qv0s7VYJPvDyOu3bhIKzVhPWvFzdgy4hd6U3lNhkeyHtkUWlgsjsM2" +
        "t0E4G298GR51RPQIDAQAB"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val operations = Mutex()
    private val publicKey by lazy {
        val encoded = Base64.getDecoder().decode(LICENSING_KEY)
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encoded))
    }
    private val receiptFile by lazy {
        AtomicFile(File(TomomixApp.instance.noBackupFilesDir, "premium-receipt.json"))
    }
    private var cachedReceiptLoaded = false
    private var connectedOnce = false

    private val client by lazy {
        BillingClient.newBuilder(TomomixApp.instance)
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .setListener { result, purchases ->
                scope.launch {
                    operations.withLock {
                        try {
                            when (result.responseCode) {
                                BillingResponseCode.OK -> {
                                    val updated = purchases.orEmpty().filter { PRODUCT_ID in it.products }
                                    val purchase = updated.firstOrNull {
                                        it.purchaseState == Purchase.PurchaseState.PURCHASED && isVerifiedPremium(it)
                                    }
                                    when {
                                        purchase != null -> {
                                            grant(purchase)
                                            message = null
                                        }
                                        updated.any { it.purchaseState == Purchase.PurchaseState.PENDING } -> pending = true
                                        else -> message = tr(R.string.google_play_couldn_t_verify_the_purchase)
                                    }
                                }
                                BillingResponseCode.ITEM_ALREADY_OWNED -> restoreFromPlay()
                                BillingResponseCode.USER_CANCELED -> Unit
                                else -> message = tr(R.string.the_purchase_couldn_t_be_completed_try_a)
                            }
                        } finally {
                            purchaseInProgress = false
                        }
                    }
                }
            }
            .build()
    }

    var isOwned by mutableStateOf(false)
        private set
    val isPremium: Boolean get() = isOwned || (BuildConfig.DEBUG && Settings.premiumOverride)

    /**
     * For the home-screen widget, which can be drawn before the app has
     * checked its purchase this run: the cached, verified receipt counts too.
     */
    fun isPremiumForWidget(): Boolean = isPremium || readReceipt() != null

    private var busy by mutableStateOf(false)
    private var purchaseInProgress by mutableStateOf(false)
    val working: Boolean get() = busy || purchaseInProgress
    var pending by mutableStateOf(false)
        private set
    var price by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    /**
     * The saved purchase, read before the first screen is drawn: otherwise what
     * Premium changes there (No Logo, a color theme) shows a moment late. It's a
     * small file, read once; [refreshOwnership] then checks it with Google Play.
     */
    fun loadSavedPurchase() {
        if (cachedReceiptLoaded) return
        isOwned = isOwned || readReceipt() != null
        cachedReceiptLoaded = true
    }

    fun refreshOwnership() {
        scope.launch {
            operations.withLock {
                purchaseInProgress = false
                if (!cachedReceiptLoaded) {
                    val receipt = withContext(Dispatchers.IO) { readReceipt() }
                    isOwned = isOwned || receipt != null
                    cachedReceiptLoaded = true
                }
                if (connect()) queryOwnership()
            }
        }
    }

    fun loadProduct() = runUserAction {
        price = null
        if (!connect() || !queryOwnership()) {
            message = tr(R.string.couldn_t_check_your_purchase_with_google)
        } else if (!isOwned && !pending) {
            price = findProduct()?.second?.formattedPrice
            if (price == null) message = tr(R.string.premium_isn_t_available_on_google_play_r)
        }
    }

    fun restore() = runUserAction { restoreFromPlay() }

    fun buy(activity: ComponentActivity) = runUserAction {
        if (!connect()) {
            message = tr(R.string.couldn_t_connect_to_google_play_try_agai)
            return@runUserAction
        }

        // Recheck ownership and use a fresh offer token before each checkout.
        if (!queryOwnership()) {
            message = tr(R.string.couldn_t_check_your_purchase_with_google)
            return@runUserAction
        }
        if (isOwned || pending) return@runUserAction
        val product = findProduct()
        if (product == null) {
            price = null
            message = tr(R.string.premium_isn_t_available_on_google_play_r)
            return@runUserAction
        }
        val (details, offer) = product
        if (price != offer.formattedPrice) {
            price = offer.formattedPrice
            message = tr(R.string.the_price_changed_review_it_before_buyin)
            return@runUserAction
        }
        if (activity.isFinishing || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            return@runUserAction
        }

        val item = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .apply { offer.offerToken?.let { setOfferToken(it) } }
            .build()
        purchaseInProgress = true
        val flow = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item)).build()
        when (client.launchBillingFlow(activity, flow).responseCode) {
            BillingResponseCode.OK -> Unit
            BillingResponseCode.ITEM_ALREADY_OWNED -> {
                purchaseInProgress = false
                restoreFromPlay()
            }
            else -> {
                purchaseInProgress = false
                message = tr(R.string.couldn_t_open_google_play_checkout_try_a)
            }
        }
    }

    private fun runUserAction(action: suspend () -> Unit) {
        if (working) return
        busy = true
        message = null
        scope.launch {
            try {
                operations.withLock { action() }
            } finally {
                busy = false
            }
        }
    }

    private suspend fun connect(): Boolean {
        if (connectedOnce || client.isReady) return true
        connectedOnce = suspendCancellableCoroutine { continuation ->
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (continuation.isActive) continuation.resume(result.responseCode == BillingResponseCode.OK)
                }

                override fun onBillingServiceDisconnected() {
                    if (continuation.isActive) continuation.resume(false)
                }
            })
        }
        return connectedOnce
    }

    private suspend fun findProduct(): Pair<ProductDetails, ProductDetails.OneTimePurchaseOfferDetails>? {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        val result = client.queryProductDetails(params)
        if (result.billingResult.responseCode != BillingResponseCode.OK) return null
        val details = result.productDetailsList?.firstOrNull { it.productId == PRODUCT_ID } ?: return null
        val offer = details.oneTimePurchaseOfferDetailsList?.firstOrNull {
            it.rentalDetails == null && it.preorderDetails == null
        } ?: return null
        return details to offer
    }

    private suspend fun restoreFromPlay() {
        message = when {
            !connect() || !queryOwnership() -> tr(R.string.couldn_t_check_your_purchase_with_google)
            isOwned || pending -> null
            else -> tr(R.string.no_premium_purchase_was_found_check_whic)
        }
    }

    // Only a successful Play inventory response can replace a cached entitlement.
    private suspend fun queryOwnership(): Boolean {
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        val result = client.queryPurchasesAsync(params)
        if (result.billingResult.responseCode != BillingResponseCode.OK) return false
        val matching = result.purchasesList.filter { PRODUCT_ID in it.products }
        pending = matching.any { it.purchaseState == Purchase.PurchaseState.PENDING }
        val completed = matching.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
        val purchase = completed.firstOrNull(::isVerifiedPremium)
        if (purchase == null && completed.isNotEmpty()) return false
        if (purchase != null) {
            grant(purchase)
        } else if (isOwned) {
            withContext(Dispatchers.IO) { receiptFile.delete() }
            isOwned = false
        }
        return true
    }

    private suspend fun grant(purchase: Purchase) {
        isOwned = true
        pending = false
        withContext(Dispatchers.IO) { storeReceipt(purchase) }
        if (!purchase.isAcknowledged) {
            val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
            val result = client.acknowledgePurchase(params)
            if (result.responseCode != BillingResponseCode.OK) {
                Log.w("Premium", "Play acknowledgement failed (${result.responseCode}); will retry on refresh.")
            }
        }
    }

    private fun isVerifiedPremium(purchase: Purchase): Boolean =
        purchase.packageName == BuildConfig.APPLICATION_ID &&
            PRODUCT_ID in purchase.products &&
            purchase.purchaseToken.isNotBlank() &&
            runCatching {
                val verifier = Signature.getInstance("SHA1withRSA")
                verifier.initVerify(publicKey)
                verifier.update(purchase.originalJson.toByteArray(Charsets.UTF_8))
                verifier.verify(Base64.getDecoder().decode(purchase.signature))
            }.getOrDefault(false)

    private fun readReceipt(): Purchase? = runCatching {
        val receipt = JSONObject(String(receiptFile.readFully(), Charsets.UTF_8))
        Purchase(receipt.getString("purchase"), receipt.getString("signature"))
            .takeIf { it.purchaseState == Purchase.PurchaseState.PURCHASED && isVerifiedPremium(it) }
    }.getOrNull()

    private fun storeReceipt(purchase: Purchase) {
        try {
            val receipt = JSONObject().put("purchase", purchase.originalJson).put("signature", purchase.signature)
            val stream = receiptFile.startWrite()
            try {
                stream.write(receipt.toString().toByteArray(Charsets.UTF_8))
                receiptFile.finishWrite(stream)
            } catch (error: IOException) {
                receiptFile.failWrite(stream)
                throw error
            }
        } catch (_: IOException) {
            Log.w("Premium", "Couldn’t cache the receipt for offline use.")
        }
    }
}
