package com.mochyy.mochymusic.di

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.mochyy.mochymusic.R
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object FirebaseModule {

    private fun ensureFirebaseInitialized(context: Context): FirebaseApp {
        return FirebaseApp.getApps(context).firstOrNull()
            ?: requireNotNull(FirebaseApp.initializeApp(context)) {
                "Failed to initialize default FirebaseApp; verify google-services.json."
            }
    }

    @Provides
    @Singleton
    fun provideFirebaseAuth(
        @ApplicationContext context: Context,
    ): FirebaseAuth {
        val app = ensureFirebaseInitialized(context)
        return FirebaseAuth.getInstance(app)
    }

    @Provides
    @Singleton
    fun provideFirebaseFirestore(
        @ApplicationContext context: Context,
    ): FirebaseFirestore {
        val app = ensureFirebaseInitialized(context)
        val databaseId = context.getString(R.string.firestore_database_id).trim()
        require(databaseId.isNotEmpty()) {
            "firestore_database_id resource is empty; run Firebase provisioning first."
        }
        return FirebaseFirestore.getInstance(app, databaseId)
    }
}
