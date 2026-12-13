package com.mochyy.mochymusic.di

import com.mochyy.mochymusic.notifications.InactivityReengagementManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Entry point for WorkManager's InactivityReengagementWorker, mirroring DriveBackupEntryPoint. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface InactivityReengagementEntryPoint {
    fun inactivityReengagementManager(): InactivityReengagementManager
}
