package com.mochyy.mochymusic.di

import android.content.Context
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

    @Provides
    @Singleton
    fun provideFirebaseAuth(): FirebaseAuth = FirebaseAuth.getInstance()

    @Provides
    @Singleton
    fun provideFirebaseFirestore(
        @ApplicationContext context: Context,
    ): FirebaseFirestore {
        val databaseId = context.getString(R.string.firestore_database_id).trim()
        require(databaseId.isNotEmpty()) {
            "firestore_database_id resource is empty; run Firebase provisioning first."
        }
        return FirebaseFirestore.getInstance(databaseId)
    }
}
