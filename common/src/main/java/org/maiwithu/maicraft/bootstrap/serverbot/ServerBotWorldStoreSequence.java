// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import java.util.function.LongConsumer;
import org.jetbrains.annotations.Nullable;
import org.maiwithu.maicraft.bootstrap.OwnHomeSnapshot;

/**
 * 服务端世界作用域的持久化顺序：重进世界时按序从权威库刷回内存、交接与休眠离场时按序落盘、
 * 运行现场关闭时按序释放。新增一个可落盘的存储时，只需要给对应的方法按位置加一步；
 * 总顺序是先刷库与镜像、再核对权威版本号、最后叫醒事件读者。
 *
 * <p>各库与世界组件以方法引用传入，本类只登记顺序；替身实现用于锁定调用顺序的测试。
 */
final class ServerBotWorldStoreSequence {

    /** 一份世界状态库的三种批量动作：重进时刷入、交接时落盘、关闭时释放。 */
    interface StoreLifecycle {
        void reload();

        void flush();

        void close();
    }

    /** 一份持久化事件日志的收尾动作：落盘、叫醒读者、关闭。 */
    interface EventJournalLifecycle {
        void flush();

        void wakeReaders();

        void close();
    }

    private final StoreLifecycle memory;
    private final StoreLifecycle goalRuns;
    private final StoreLifecycle experience;
    private final Runnable reservedReload;
    private final Runnable reloadPainfulBlocks;
    private final Runnable regionsRefresh;
    private final LongConsumer ownHomeRefresh;
    private final LongConsumer structureProtectionRefresh;
    private final Runnable authorityReconcile;
    private final Runnable journalSyncNow;
    private final Runnable taskEventsWake;
    private final Runnable chatEventsWake;
    private final @Nullable EventJournalLifecycle selfJournal;
    private final @Nullable EventJournalLifecycle chatJournal;
    private final Runnable navigationClose;
    private final Runnable blockScansDropAll;
    private final Runnable designStoreClose;
    private final Runnable stateStoreClose;
    // 快照时钟提前量：交接前把家与保护快照刷到未来时刻，让真人客户端立刻看到刷新后的结论；重进一次加一份。
    private long snapshotClockBoostMillis;

    ServerBotWorldStoreSequence(
            StoreLifecycle memory, StoreLifecycle goalRuns, StoreLifecycle experience, Runnable reservedReload,
            Runnable reloadPainfulBlocks, Runnable regionsRefresh, LongConsumer ownHomeRefresh,
            LongConsumer structureProtectionRefresh, Runnable authorityReconcile, Runnable journalSyncNow,
            Runnable taskEventsWake, Runnable chatEventsWake, @Nullable EventJournalLifecycle selfJournal,
            @Nullable EventJournalLifecycle chatJournal, Runnable navigationClose, Runnable blockScansDropAll,
            Runnable designStoreClose, Runnable stateStoreClose) {
        this.memory = memory;
        this.goalRuns = goalRuns;
        this.experience = experience;
        this.reservedReload = reservedReload;
        this.reloadPainfulBlocks = reloadPainfulBlocks;
        this.regionsRefresh = regionsRefresh;
        this.ownHomeRefresh = ownHomeRefresh;
        this.structureProtectionRefresh = structureProtectionRefresh;
        this.authorityReconcile = authorityReconcile;
        this.journalSyncNow = journalSyncNow;
        this.taskEventsWake = taskEventsWake;
        this.chatEventsWake = chatEventsWake;
        this.selfJournal = selfJournal;
        this.chatJournal = chatJournal;
        this.navigationClose = navigationClose;
        this.blockScansDropAll = blockScansDropAll;
        this.designStoreClose = designStoreClose;
        this.stateStoreClose = stateStoreClose;
    }

    /** 交接或休眠离场的落盘顺序：先刷库与镜像，再核对权威版本号，最后叫醒事件读者。 */
    void flushForHandover() {
        memory.flush();
        goalRuns.flush();
        experience.flush();
        authorityReconcile.run();
        journalSyncNow.run();
        if (selfJournal != null) selfJournal.flush();
        if (chatJournal != null) chatJournal.flush();
        taskEventsWake.run();
        chatEventsWake.run();
        if (selfJournal != null) selfJournal.wakeReaders();
        if (chatJournal != null) chatJournal.wakeReaders();
    }

    /** 服务端角色重进世界：按序把权威库里的世界记忆、目标运行、预留、吃亏方块与保护快照刷回内存。 */
    void reloadFromAuthority() {
        memory.reload();
        goalRuns.reload();
        experience.reload();
        reservedReload.run();
        reloadPainfulBlocks.run();
        regionsRefresh.run();
        snapshotClockBoostMillis += OwnHomeSnapshot.REFRESH_MILLIS;
        long boostedNow = System.currentTimeMillis() + snapshotClockBoostMillis;
        ownHomeRefresh.accept(boostedNow);
        structureProtectionRefresh.accept(boostedNow);
    }

    /** 服务端运行现场关闭：释放世界记忆、目标运行、聊天事件日志、寻路算路池与自建文档库长连接。 */
    void closeAll() {
        memory.close();
        goalRuns.close();
        experience.close();
        if (chatJournal != null) chatJournal.close();
        navigationClose.run();
        blockScansDropAll.run();
        designStoreClose.run();
        stateStoreClose.run();
    }

    /** 只同步事件日志镜像，不动世界状态；角色从未进过世界时的每刻离线推进走这里。 */
    void syncJournals() {
        journalSyncNow.run();
    }

    /** 快照时钟提前量的当前值：每刻推进刷新家与保护快照要用同一个偏移后的时间。 */
    long snapshotClockBoostMillis() {
        return snapshotClockBoostMillis;
    }
}
