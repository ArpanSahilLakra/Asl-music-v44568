package com.mochyy.mochymusic.firebase

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import org.json.JSONObject

enum class OperationType {
    CREATE,
    UPDATE,
    DELETE,
    LIST,
    GET,
    WRITE,
}

fun buildFirestoreErrorJson(
    error: Throwable,
    operationType: OperationType,
    path: String?,
): String {
    val user = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
    val providerInfo = JSONArray().apply {
        user?.providerData?.forEach { profile ->
            put(
                JSONObject().apply {
                    put("providerId", profile.providerId)
                    put("displayName", profile.displayName ?: JSONObject.NULL)
                    put("email", profile.email ?: JSONObject.NULL)
                    put("photoUrl", profile.photoUrl?.toString() ?: JSONObject.NULL)
                },
            )
        }
    }

    val payload = JSONObject().apply {
        put("error", error.message ?: error.toString())
        put("operationType", operationType.name.lowercase())
        put("path", path ?: JSONObject.NULL)
        put(
            "authInfo",
            JSONObject().apply {
                put("userId", user?.uid ?: JSONObject.NULL)
                put("email", user?.email ?: JSONObject.NULL)
                put("emailVerified", user?.isEmailVerified ?: false)
                put("isAnonymous", user?.isAnonymous ?: false)
                put("tenantId", user?.tenantId ?: JSONObject.NULL)
                put("providerInfo", providerInfo)
            },
        )
    }
    return payload.toString()
}

fun logFirestoreError(
    error: Throwable,
    operationType: OperationType,
    path: String?,
): String {
    val json = buildFirestoreErrorJson(error, operationType, path)
    Log.e("FirestoreError", json, error)
    return json
}

fun handleFirestoreError(
    error: Throwable,
    operationType: OperationType,
    path: String?,
): Nothing {
    val json = logFirestoreError(error, operationType, path)
    throw IllegalStateException("Firestore error: $json", error)
}
