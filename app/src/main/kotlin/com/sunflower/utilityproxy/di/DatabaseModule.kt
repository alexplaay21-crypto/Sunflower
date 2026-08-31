package com.sunflower.utilityproxy.di

import android.content.Context
import androidx.room.Room
import com.sunflower.utilityproxy.data.local.ServerDao
import com.sunflower.utilityproxy.data.local.SubscriptionDao
import com.sunflower.utilityproxy.data.local.SunflowerDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): SunflowerDatabase =
        Room.databaseBuilder(context, SunflowerDatabase::class.java, "sunflower.db")
            // ИСПРАВЛЕНО: до первого релиза (version остаётся 1, миграций
            // ещё не существует, exportSchema=false — см. SunflowerDatabase.kt)
            // схема ServerEntity/SubscriptionEntity ещё меняется. Без этого
            // вызова любое изменение набора колонок при ПЕРЕУСТАНОВКЕ APK
            // поверх уже существующей локальной БД (а не чистой установке)
            // роняет приложение с IllegalStateException прямо на первом
            // экране (ServersScreen → ServerDao.observeAll()) — выглядит как
            // "собралось, но дальше не открывается". Как только появится
            // первая настоящая миграция (version станет 2), это место нужно
            // будет заменить на .addMigrations(MIGRATION_1_2) и убрать
            // fallbackToDestructiveMigration, иначе апгрейд для реальных
            // пользователей будет тихо стирать их серверы/подписки.
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    fun provideSubscriptionDao(database: SunflowerDatabase): SubscriptionDao = database.subscriptionDao()

    @Provides
    fun provideServerDao(database: SunflowerDatabase): ServerDao = database.serverDao()
}
