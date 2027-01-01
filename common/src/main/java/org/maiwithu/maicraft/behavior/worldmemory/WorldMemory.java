// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.worldmemory;

import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.maiwithu.maicraft.behavior.travel.spi.PortalFace;
import org.maiwithu.maicraft.behavior.perception.RemembersSightings;
import org.maiwithu.maicraft.behavior.permission.ReadsRememberedPlaces;
import org.maiwithu.maicraft.kernel.goal.RemembersPlaces;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.storage.DeferredFlusher;
import org.maiwithu.maicraft.kernel.storage.DocumentStore;

/**
 * 世界记忆：角色记得自己看过、到过、用过的东西——箱子在哪、里面大概有什么、
 * 在哪用过工作台、哪里大概有什么。给得出"哪里大概有什么"，给不出"现在一定有什么"。
 *
 * <p>使用纪律写在查询与写入的分工里：这里存的是记忆不是事实，记忆可能过时，
 * 拿到查询结果的使用方必须到现场核对再动手；箱子里有什么，开了才算数，
 * 所以容器内容只在调用方真的打开看全了之后经写入口记下来，界面没同步全时不许把初始空槽当缺货记。
 *
 * <p>记忆按世界身份分开存：构造时传入文档库与世界身份编号，连到另一个世界时
 * 由身份编号隔离，读不到上一个世界的记忆。
 */
public final class WorldMemory implements RemembersPlaces, RemembersRegions, RemembersSightings,
        ReadsRememberedPlaces {

    /** 文档库里的范围名：世界记忆的数据都存这个范围下，与别的用途互不覆盖。 */
    public static final String SCOPE = "world-memory";

    /** 床那条记忆里"真睡过"的那一项。 */
    public static final String SLEPT_IN = "睡过";

    private static final String DOCUMENT_KEY = "memory";
    // 整册记忆的存盘预算：一个角色长期记得的箱子、设施、产地几千条也用不到这么多；超出时整册不写，不做截断。
    private static final int DOCUMENT_LIMIT = 8 * 1024 * 1024;
    /** 改过的记忆最多隔多久存一次盘：感知每隔几刻就会写一笔，逐笔落盘会让游戏卡顿。 */
    private static final long FLUSH_INTERVAL_NANOS = 5_000_000_000L;
    private static final Logger LOG = LoggerFactory.getLogger(WorldMemory.class);

    /** 重要记忆变更通知（地标、地盘、加工站、建筑或机器档案）：供上层发出 world_memory_changed 事件。 */
    @FunctionalInterface
    public interface ChangeListener {
        /** @param changeKind 变化分类（landmark/region/station/building/machine） */
        void onChanged(String changeKind, String targetName, String summary);
    }

    private final DocumentStore documents;
    private final String worldKey;
    private final MemoryCodec codec = new MemoryCodec();
    /** 读进来的整册记忆；第一次用到时从文档库读，之后读写都在这里，改过就隔一阵存一次盘。 */
    private volatile MemoryBook book;
    private volatile MemoryBook lastSavedBook;
    private MemoryBook indexedBook;
    private final Map<SpotKey, List<MemoryRecord>> spotIndex = new HashMap<>();
    private final List<MemoryRecord> siteIndex = new ArrayList<>();
    private volatile boolean dirty;
    private long lastFlushNanos = System.nanoTime();
    private ChangeListener changeListener;
    private final long flushIntervalNanos;
    /** 周期异步写盘交延迟刷盘器：仅客户端经由 withAsyncPeriodicFlush 启用，保证渲染主线程零写盘卡顿。 */
    private final DeferredFlusher<MemoryBook> flusher;

    private record SpotKey(int x, int y, int z) {
        static SpotKey of(WorldPosition position) {
            return new SpotKey(position.x(), position.y(), position.z());
        }
    }

    public WorldMemory(DocumentStore documents, String worldKey) {
        this(documents, worldKey, false, FLUSH_INTERVAL_NANOS);
    }

    /**
     * 启用合并去重的后台周期落盘（客户端专用）：感知写入到点时只交出不可变快照给守护单线程写盘，
     * 不在渲染主线程执行 JSON 编码或 SQLite 事务；离开世界时须调用 {@link #close()} 先落盘再停线程。
     */
    public static WorldMemory withAsyncPeriodicFlush(DocumentStore documents, String worldKey) {
        return new WorldMemory(documents, worldKey, true, FLUSH_INTERVAL_NANOS);
    }

    WorldMemory(DocumentStore documents, String worldKey, boolean asyncPeriodicFlush, long flushIntervalNanos) {
        this.documents = documents;
        this.worldKey = worldKey;
        this.flushIntervalNanos = flushIntervalNanos;
        // 写盘回调：编码整册记忆并写库；与上次存盘恒等相同的册子跳过不写。写失败留在内存里
        // （dirty 仍为真），同步刷与下一次投递都会带最新整册重写，所以恒返回真、不必放回旧快照。
        this.flusher = asyncPeriodicFlush ? new DeferredFlusher<>("maicraft-world-memory-flush",
                this::writeSavedSnapshot, snapshot -> snapshot == lastSavedBook) : null;
    }

    /** 挂接重要记忆变更监听器（如地标与档案增改删），传 null 表示取消监听。 */
    public void setChangeListener(ChangeListener listener) {
        this.changeListener = listener;
    }

    private void notifyChanged(String changeKind, String targetName, String summary) {
        ChangeListener listener = this.changeListener;
        if (listener != null) {
            listener.onChanged(changeKind, targetName, summary);
        }
    }

    /**
     * 把改过的记忆存盘：离开世界、客户端退出前必须调用一次，平时修改后也会隔一阵自动存。
     * 存盘失败只记日志、保留在内存里下次再试，不让一次写盘失败打断游戏刻。
     */
    public void flush() {
        if (flusher == null) {
            flushBookNow();
            return;
        }
        // 先清掉待写快照再持写锁写全量：在途排空不会拿旧快照覆写刚写进库的新册子。
        flusher.clearPendingAndRun(this::flushBookNow);
    }

    /** 离开世界或关闭会话时调用：先同步刷盘当前记忆，再干净停掉后台周期写盘线程。 */
    public void close() {
        flush();
        if (flusher == null) {
            return;
        }
        flusher.close();
    }

    // 渲染主线程到点只把不可变整册快照投递进延迟刷盘器并唤醒单一守护线程，不在主线程做 JSON 编码和 SQLite 事务。
    private void enqueueAsyncFlush(MemoryBook snapshot) {
        lastFlushNanos = System.nanoTime();
        flusher.submit(snapshot);
    }

    // 持写锁语义下的同步存盘：写内存里最新的整册，而不是待写槽里可能落后的快照，
    // 保证"明确交代的事"（记地点、圈地盘、忘掉一条）此刻的状态一定落盘。
    private void flushBookNow() {
        MemoryBook current = book;
        if (!dirty || current == null) {
            return;
        }
        if (current == lastSavedBook) {
            dirty = false;
            return;
        }
        writeSavedSnapshot(current);
        lastFlushNanos = System.nanoTime();
    }

    // 给延迟刷盘器的写盘回调：编码整册记忆并写库，写成了记下"已存到这一版"。
    private boolean writeSavedSnapshot(MemoryBook snapshot) {
        try {
            documents.write(SCOPE, worldKey, DOCUMENT_KEY, codec.encode(snapshot), false);
            lastSavedBook = snapshot;
            if (book == snapshot) {
                dirty = false;
            }
            return true;
        } catch (IOException failure) {
            LOG.warn("世界记忆存盘失败，留在内存里下次再试", failure);
            return true;
        }
    }

    /**
     * 清空内存脏标并重新从文档库读入整册世界记忆与查询索引：
     * 供服务端角色重新唤醒或客户端合入权威同步后立刻看到最新地标、箱子与档案引用，不误触变更监听器。
     */
    public void reload() {
        if (flusher == null) {
            resetFromStore();
            return;
        }
        // 重置前先清掉待写快照：在途排空不会拿旧快照覆写刚同步的新库。
        flusher.clearPendingAndRun(this::resetFromStore);
    }

    // 持写锁语义下清空内存并从文档库重读整册世界记忆与查询索引，重建后的册子直接记成"已存到这一版"。
    private void resetFromStore() {
        book = null;
        lastSavedBook = null;
        indexedBook = null;
        spotIndex.clear();
        siteIndex.clear();
        dirty = false;
        lastFlushNanos = System.nanoTime();
        MemoryBook fresh = readBook();
        dirty = false;
        lastSavedBook = fresh;
        ensureIndex(fresh);
    }

    /**
     * 记下一个亲眼看到的容器：看见这里有只箱子，但没打开过。
     * 内容保持"没确认过"，不凭外观猜里面有什么。
     */
    public void rememberContainerSeen(WorldPosition position, String blockType, Instant when) {
        upsertSighting(new MemoryRecord(MemoryKind.CONTAINER, position, blockType, null, MemoryOrigin.SEEN, when));
    }

    /**
     * 记一个亲眼看到的工作站：看见它在这里，来源只算亲眼看到，用过一次才升"亲手用过"。
     */
    @Override
    public void workstationSeen(WorldPosition position, String blockType, Instant when) {
        upsertSighting(new MemoryRecord(MemoryKind.WORKSTATION, position, blockType, null, MemoryOrigin.SEEN, when));
    }

    /** 感知写来的亲眼看到的容器：看见这里有只箱子，但没打开过，规矩与直接写入一致。 */
    @Override
    public void containerSeen(WorldPosition position, String blockType, Instant when) {
        rememberContainerSeen(position, blockType, when);
    }

    /** 感知写来的产地线索：路过看见的这一片有什么，规矩与 rememberSite 一致。 */
    @Override
    public void siteSeen(WorldPosition position, List<String> roughlyThere, Instant when) {
        rememberSite(position, roughlyThere, when);
    }

    /**
     * 核验世界记忆里的容器记录：仅当亲眼看清那一格、确认它已不再是原容器方块时，从世界记忆中即时淘汰；
     * 没看清（被遮挡、未加载、别的维度）时读不出方块，记忆保留，等真看见再核对。
     */
    @Override
    public void pruneGoneContainers(Function<WorldPosition, Optional<String>> observedBlockAt,
            Predicate<String> isContainer) {
        if (observedBlockAt == null || isContainer == null) {
            return;
        }
        // 直接扫内存中的原列表并在未删减时零分配返回，避免每刻按时间全表排序复制整册记录。
        List<WorldPosition> gone = null;
        for (MemoryRecord record : readBook().records()) {
            if (record.kind() != MemoryKind.CONTAINER) continue;
            String here = observedBlockAt.apply(record.position()).orElse(null);
            if (here == null) continue;
            if (!isContainer.test(here) || (record.blockType() != null && !record.blockType().equals(here))) {
                if (gone == null) gone = new ArrayList<>();
                gone.add(record.position());
            }
        }
        if (gone != null) {
            List<WorldPosition> removed = gone;
            modifyAndSave(current -> current.withoutAll(MemoryKind.CONTAINER, removed));
        }
    }

    /**
     * 记下一个开过的容器：真的打开过、界面内容完整看到了，才知道里面有什么。
     * 内容确认是空的就记空列表——空箱子和没开过的箱子是两回事。
     * 调用方负责只在内容完整同步时调用；看了一半就记，记下的缺货会误导后面的取物。
     */
    public void rememberContainerOpened(WorldPosition position, String blockType,
            List<String> contents, Instant when) {
        upsert(new MemoryRecord(MemoryKind.CONTAINER, position, blockType, contents, MemoryOrigin.USED, when));
    }

    /** 记下一个亲手放下或亲手用过的工作站：床、工作台、熔炉这类，放下或用过一次就知道它在这里、能用；
     *  「收回自己放下的东西」认的也是这条账。 */
    public void rememberWorkstationUsed(WorldPosition position, String blockType, Instant when) {
        upsert(new MemoryRecord(MemoryKind.WORKSTATION, position, blockType, null, MemoryOrigin.USED, when));
    }

    /**
     * 记一张真睡下过的床：和亲手用过的设施同一条，内容多记一项"睡过"。放下床只记亲手用过，
     * 圈"她自己的家"只认真睡过的，免得路上随手放的一张床把那一片当成家。
     */
    public void rememberBedSleptIn(WorldPosition position, String blockType, Instant when) {
        upsert(new MemoryRecord(MemoryKind.WORKSTATION, position, blockType, List.of(SLEPT_IN), MemoryOrigin.USED, when));
    }

    /** 记一条产地线索：在这附近见过什么，例如路过时看到这一片有煤矿。只有大概位置，到现场要再找。 */
    public void rememberSite(WorldPosition position, List<String> roughlyThere, Instant when) {
        upsertSighting(new MemoryRecord(MemoryKind.SITE, position, null, roughlyThere, MemoryOrigin.SEEN, when));
    }

    /**
     * 记一条到访核实过的产地线索：身体到过这一片并核实了脚下是什么（跑图走到群系里、
     * 站上平台、走到东西跟前）。位置与内容与远望线索同一条纪律，来源标到访；
     * 同一个位置先记过远望的，合并后升级成到访，不会退回去。
     */
    public void rememberSiteVisited(WorldPosition position, List<String> roughlyThere, Instant when) {
        upsert(new MemoryRecord(MemoryKind.SITE, position, null, roughlyThere, MemoryOrigin.VISITED, when));
    }

    /** 记下一块自己垫的临时方块：放下并确认后记，收回后用 forget 抹掉。内容只有一项，是垫它的用途（例如"施工"），
     * 任务结束、失败、取消都按这本账收；重启后也从这里读回还没收的。
     */
    public void rememberTemporaryBlock(WorldPosition position, String blockType, String purpose, Instant when) {
        upsert(new MemoryRecord(MemoryKind.TEMPORARY_BLOCK, position, blockType, List.of(purpose), MemoryOrigin.USED, when));
    }

    /** 记一台自己建起的机器：锚点与档案名，机器施工建档或改档时写入，observe 的记忆清单里看得到。 */
    public void rememberMachine(WorldPosition position, String archiveName, Instant when) {
        upsert(new MemoryRecord(MemoryKind.MACHINE, position, archiveName, null, MemoryOrigin.USED, when));
        notifyChanged("machine", archiveName, "记下机器档案「" + archiveName + "」");
    }

    /** 记一栋自己盖起的建筑：锚点与档案名，盖完建档或改档时写入，observe 的记忆清单里看得到，按名字也指得过去。 */
    public void rememberBuilding(WorldPosition position, String archiveName, Instant when) {
        upsert(new MemoryRecord(MemoryKind.BUILDING, position, archiveName, null, MemoryOrigin.USED, when));
        notifyChanged("building", archiveName, "记下建筑档案「" + archiveName + "」");
    }

    /** 还没收回的临时方块，记录时刻新的在前。 */
    public List<MemoryRecord> temporaryBlocks() {
        return allRecords().stream().filter(record -> record.kind() == MemoryKind.TEMPORARY_BLOCK).toList();
    }

    /** 忘掉一条记忆：到现场发现东西没了、搬走了，留着旧记录只会再骗一次。 */
    public void forget(MemoryKind kind, WorldPosition position) {
        modifyAndSave(book -> book.without(kind, position));
    }

    /** 只在明确选择基地时改用途，门、建筑、箱子和在途批次都留在原地。 */
    public void rememberBase(RememberedBase base) {
        modifyAndSave(book -> book.withBase(base));
        notifyChanged("landmark", base.name(), "基地用途变更「" + base.name() + "」");
    }

    /** 按名字列出全部基地，包含目前停用的。 */
    public List<RememberedBase> bases() {
        return readBook().bases().values().stream().sorted(Comparator.comparing(RememberedBase::name)).toList();
    }

    /** 基地的固定名字和主基地的“家”一起使用。 */
    public boolean baseLandmark(String name) {
        return readBook().baseLandmark(name);
    }

    /** 名字是基地原名，搬过家也能查到旧址。 */
    public Optional<RememberedBase> base(String name) {
        return Optional.ofNullable(readBook().bases().get(name));
    }

    /** 设施按所在位置归属，调整范围时不需要重写每一只箱子。 */
    public Optional<RememberedBase> baseAt(WorldPosition at, String dimension) {
        return RememberedBase.at(readBook().bases().values(), at, dimension);
    }

    /** C 玩家选择：自动备料不前往已经停用的基地，点名出行和操作仍按原地点执行。 */
    @Override
    public boolean inRetiredBase(WorldPosition at, String dimension) {
        return baseAt(at, dimension).map(base -> base.status() == RememberedBase.Status.RETIRED).orElse(false);
    }

    /** 自己找设施时才排除停用基地，普通查询和玩家地盘保护仍读取完整记忆。 */
    public List<MemoryRecord> suppliesNear(WorldPosition center, double radius) {
        return recordsNear(center, radius).stream()
                .filter(record -> !inRetiredBase(record.position(), center.dimension())).toList();
    }

    /** 记住一个按名字叫的地点（家、床这类）；同名地点用新位置覆盖。 */
    @Override
    public void remember(String name, WorldPosition position) {
        modifyAndSave(book -> book.withPlace(name, position));
        notifyChanged("landmark", name, "记住地标「" + name + "」");
    }

    /**
     * 记住一块"这是玩家的地盘"：亲眼看着别人圈出来、盖起来的一片，保护判断把里面的东西都当受保护。
     * 半径必须为正；同名区域用新范围覆盖。记区域的入口在世界记忆上，读的接口是 RemembersRegions。
     */
    public void rememberRegion(String name, WorldPosition center, int radiusBlocks) {
        modifyAndSave(book -> book.withRegion(new RememberedRegion(name, center, radiusBlocks)));
        notifyChanged("region", name, "圈下玩家地盘「" + name + "」");
    }

    /** 忘掉一块区域：地界变了或记错了；名字没记过就不动。 */
    public void forgetRegion(String name) {
        boolean existed = readBook().regions().containsKey(name);
        modifyAndSave(book -> book.withoutRegion(name));
        if (existed) {
            notifyChanged("region", name, "忘掉玩家地盘「" + name + "」");
        }
    }

    /** 记住一座命名箱式加工站（投料与取货容器及排除表）；同名覆盖并立刻存盘。 */
    public void rememberStation(RememberedStation station) {
        modifyAndSave(book -> book.withStation(station));
        notifyChanged("station", station.name(), "标注箱式加工站「" + station.name() + "」");
    }

    /** 忘掉一座命名箱式加工站；名字没记过就不动，返回有没有真的忘掉。 */
    public boolean forgetStation(String name) {
        if (readBook().stations().containsKey(name)) {
            modifyAndSave(book -> book.withoutStation(name));
            notifyChanged("station", name, "忘掉箱式加工站「" + name + "」");
            return true;
        }
        return false;
    }

    /** 按名字查记住的箱式加工站；没记过给空。 */
    public Optional<RememberedStation> station(String name) {
        return Optional.ofNullable(readBook().stations().get(name));
    }

    /** 只存门面快照，重新进世界时不需要入口区块已经加载。 */
    public List<RememberedPortal> portals() {
        return readBook().portals();
    }

    /** 重看同一面门时只更新变化的事实，避免每次走过都重新写整册。 */
    public void rememberPortals(String dimension, List<PortalFace> seen, Instant when) {
        if (seen.isEmpty()) return;
        List<RememberedPortal> next = new ArrayList<>(portals());
        boolean changed = false;
        for (PortalFace face : seen) {
            var old = next.stream().filter(p -> dimension.equals(p.dimension()) && face.id().equals(p.face().id()))
                    .findFirst().orElse(null);
            if (old != null && face.equals(old.face())) continue;
            if (old != null) next.remove(old);
            next.add(new RememberedPortal(dimension, face, when));
            changed = true;
        }
        if (changed) modify(book -> book.withPortals(next));
    }

    /** 只撤掉在入口附近确认失效的旧记录，途中已经看见并更新的出口不能一起撤掉。 */
    public void forgetPortals(Predicate<RememberedPortal> gone) {
        List<RememberedPortal> kept = portals().stream().filter(gone.negate()).toList();
        if (kept.size() != portals().size()) modify(book -> book.withPortals(kept));
    }

    /** 全部记住的箱式加工站，按名字排好。 */
    public List<RememberedStation> stations() {
        return readBook().stations().values().stream()
                .sorted(Comparator.comparing(RememberedStation::name))
                .toList();
    }

    /** 指定途径与维度下全部记住的箱式加工站，按名字排好；dimension 为 null 时不限维度。 */
    public List<RememberedStation> stationsFor(String via, String dimension) {
        return readBook().stations().values().stream()
                .filter(station -> station.via().equals(via))
                .filter(station -> station.inDimension(dimension))
                .sorted(Comparator.comparing(RememberedStation::name))
                .toList();
    }

    /** 按范围清掉的一个命名地点：保留原名和原坐标，误清时可照着记回。 */
    public record ForgottenPlace(String name, WorldPosition position) {}

    /** 按范围清理记忆的结果：清掉的命名地点列表，以及容器、工作站、产地线索各清了多少条。 */
    public record AreaForgotten(List<ForgottenPlace> places, int container, int workstation, int site) {
        public AreaForgotten {
            places = List.copyOf(places);
        }

        public int totalRemoved() {
            return places.size() + container + workstation + site;
        }
    }

    /**
     * 按范围清掉同一维度半径内的失效记忆（服主重生成地形后用）：清命名地点、容器、工作站、产地线索；
     * 圈的地盘、建筑档案、机器档案和还没收回的临时方块不动。
     */
    public AreaForgotten forgetArea(WorldPosition center, int radiusBlocks) {
        MemoryBook.AreaRemoval removal = readBook().withoutArea(
                pos -> sameDimension(pos, center) && distance(pos, center) <= radiusBlocks);
        if (removal.changed()) {
            modifyAndSave(ignored -> removal.book());
        }
        return removal.forgotten();
    }

    /** 忘掉一个按名字记的地点；名字没记过就不动，返回有没有真的忘掉。 */
    public boolean forgetPlace(String name) {
        // 先查再删：名字没记过时不进文档库的事务，也如实回答没忘掉什么。
        if (readBook().places().containsKey(name)) {
            modifyAndSave(book -> book.withoutPlace(name));
            notifyChanged("landmark", name, "忘掉地标「" + name + "」");
            return true;
        }
        return false;
    }

    /** 全部记住的区域，按名字排好；保护判断逐块核对位置在不在里面。 */
    @Override
    public List<RememberedRegion> regions() {
        return readBook().regions().values().stream()
                .sorted(Comparator.comparing(RememberedRegion::name))
                .toList();
    }

    /** 按名字查记住的区域：圈地盘时说清原来圈的是哪儿、忘掉时知道有没有这一块；没圈过就给空。 */
    public Optional<RememberedRegion> region(String name) {
        return Optional.ofNullable(readBook().regions().get(name));
    }

    /** 查某个位置某类东西的记忆；没有就给空。 */
    public Optional<MemoryRecord> recordAt(MemoryKind kind, WorldPosition position) {
        return readBook().records().stream()
                .filter(record -> record.kind() == kind && MemoryRecord.sameSpot(record.position(), position))
                .findFirst();
    }

    /**
     * 查"哪里大概有什么"：以一个位置为圆心，同一个维度、给定方块距离内的全部记忆，近的在前。
     *
     * <p>结果按记录时刻从新到旧排，供取物来源问询、找设施、保护判断挑候选；
     * 每条都只是记忆，用之前到现场核对。
     */
    public List<MemoryRecord> recordsNear(WorldPosition center, double radiusBlocks) {
        record Scored(MemoryRecord record, double distance) {}
        return readBook().records().stream()
                .filter(record -> sameDimension(record.position(), center))
                .map(record -> new Scored(record, distance(record.position(), center)))
                .filter(scored -> scored.distance() <= radiusBlocks)
                // 距离近的先去核对；同远近的先核对新记忆，旧记忆更可能已经变了。
                .sorted(Comparator.<Scored>comparingDouble(Scored::distance)
                        .thenComparing(scored -> scored.record().recordedAt(), Comparator.reverseOrder()))
                .map(Scored::record)
                .toList();
    }

    /** 全部记忆，记录时刻新的在前；调用方自己分组过滤时用它，不要悄悄截断。 */
    public List<MemoryRecord> allRecords() {
        return readBook().records().stream()
                .sorted(Comparator.comparing(MemoryRecord::recordedAt).reversed())
                .toList();
    }

    /** 记过的全部地点，名字到位置；observe 的世界记忆视图按它列出，不截断。 */
    public Map<String, WorldPosition> places() {
        return Map.copyOf(readBook().places());
    }

    /**
     * 按名字查记过的地点；没记过这个地名，再找同名的建筑档案、机器档案（盖完、建完自动记的那一条），
     * 盖好的房子按名字也指得过去。
     */
    public Optional<WorldPosition> place(String name) {
        WorldPosition remembered = readBook().places().get(name);
        if (remembered != null) return Optional.of(remembered);
        List<MemoryRecord> records = allRecords();
        for (MemoryKind kind : List.of(MemoryKind.BUILDING, MemoryKind.MACHINE)) {
            for (MemoryRecord record : records) {
                if (record.kind() == kind && name.equals(record.blockType())) return Optional.of(record.position());
            }
        }
        return Optional.empty();
    }

    /** 记下或更新一条记忆；同一个东西（产地按片认，其余按格认）只留合并后的一条。 */
    private void upsert(MemoryRecord incoming) {
        modify(book -> book.withRecord(incoming));
    }

    // 感知每刻上报同一处已记住且事实无变化的设施/产地时直接跳过，不触发整册拷贝与 5 秒存盘。
    private void upsertSighting(MemoryRecord incoming) {
        MemoryBook current = readBook();
        ensureIndex(current);
        List<MemoryRecord> candidates = incoming.kind() == MemoryKind.SITE
                ? siteIndex
                : spotIndex.getOrDefault(SpotKey.of(incoming.position()), List.of());
        MemoryRecord matched = null;
        int matchCount = 0;
        for (MemoryRecord candidate : candidates) {
            if (candidate.sameThing(incoming)) {
                matched = candidate;
                matchCount++;
                if (matchCount > 1) break;
            }
        }
        if (matchCount == 1 && sightingUnchanged(matched, incoming)) {
            return;
        }
        upsert(incoming);
    }

    private void ensureIndex(MemoryBook current) {
        if (indexedBook == current) return;
        spotIndex.clear();
        siteIndex.clear();
        for (MemoryRecord record : current.records()) {
            if (record.kind() == MemoryKind.SITE) {
                siteIndex.add(record);
            } else if (record.kind() == MemoryKind.CONTAINER || record.kind() == MemoryKind.WORKSTATION) {
                spotIndex.computeIfAbsent(SpotKey.of(record.position()), ignored -> new ArrayList<>(1)).add(record);
            }
        }
        indexedBook = current;
    }

    // 已有记忆的来源不弱于新观察、维度已完备且类型与内容均未变化时直接跳过，
    // 避免角色原地反复看见同一设施时仅因刷新记录时刻而周期性标脏写盘并触发多人同步推包。
    private static boolean sightingUnchanged(MemoryRecord existing, MemoryRecord incoming) {
        if (MemoryOrigin.stronger(existing.origin(), incoming.origin()) != existing.origin()) return false;
        if (existing.position().dimension() == null && incoming.position().dimension() != null) return false;
        if (incoming.blockType() != null && !incoming.blockType().equals(existing.blockType())) return false;
        return incoming.contents() == null || incoming.contents().equals(existing.contents());
    }

    // 修改只改内存里的这一册并记下"改过了"；距上次存盘够久才落盘或投递异步写盘器，逐笔落盘会拖慢游戏刻。
    private void modify(UnaryOperator<MemoryBook> change) {
        MemoryBook updated = change.apply(readBook());
        book = updated;
        dirty = true;
        if (System.nanoTime() - lastFlushNanos >= flushIntervalNanos) {
            if (flusher != null) {
                enqueueAsyncFlush(updated);
            } else {
                flush();
            }
        }
    }

    // 明确交代的事（记地点、圈地盘、忘掉一条）改了立刻存盘：保护判断靠它们，不能因为没赶上存盘就丢了。
    private void modifyAndSave(UnaryOperator<MemoryBook> change) {
        modify(change);
        flush();
    }

    private MemoryBook readBook() {
        if (book == null) {
            MemoryBook stored;
            try {
                stored = codec.decode(documents.read(SCOPE, worldKey, DOCUMENT_KEY, DOCUMENT_LIMIT));
            } catch (IOException failure) {
                throw new UncheckedIOException("world_memory_read_failed", failure);
            }
            // 读进来先把同一个东西的多条记录并成一条（早先存下的同一片树林可能有上百条"这里有木头"）；
            // 并过就记成改过，下次存盘写回并好的册子。
            book = stored.withDuplicatesMerged();
            dirty = book != stored;
        }
        return book;
    }

    // 没写维度的位置是"当时所在的维度"：与任何维度都算同一个，和地盘、丢弃落点的认法一致。
    // 原来要求两边都不写或写得一样，感知记的箱子（不带维度）与按角色位置（带维度）查附近对不上，
    // 开过的箱子查不到、没开过的那条一直留着，拿东西每次都绕去翻同一只箱子。
    private static boolean sameDimension(WorldPosition first, WorldPosition second) {
        return first.dimension() == null || second.dimension() == null
                || first.dimension().equals(second.dimension());
    }

    private static double distance(WorldPosition first, WorldPosition second) {
        double dx = first.x() - second.x();
        double dy = first.y() - second.y();
        double dz = first.z() - second.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
