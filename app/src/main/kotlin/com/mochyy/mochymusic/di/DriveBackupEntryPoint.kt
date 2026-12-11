package com.mochyy.mochymusic.di

import com.mochyy.mochymusic.backup.DriveBackupManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Entry point for WorkManager's DriveBackupWorker, mirroring ScrobblerEntryPoint. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DriveBackupEntryPoint {
    fun driveBackupManager(): DriveBackupManager
}
