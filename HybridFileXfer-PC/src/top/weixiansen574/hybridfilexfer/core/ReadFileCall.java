package top.weixiansen574.hybridfilexfer.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicLong;

import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;

public abstract class ReadFileCall implements Callable<Void>, ProgressSource {
    public static final FileBlock END_POINT = new FileBlock(true, -1, "END_POINT", 0, 0, -1, null);
    public static final FileBlock INTERRUPT = new FileBlock(true, -1, "INTERRUPT", 0, 0, -1, null);
    public static final FileBlock READ_ERROR = new FileBlock(true, -1, "READ_ERROR", 0, 0, -1, null);
    public static final FileBlock WRITE_ERROR = new FileBlock(true, -1, "WRITE_ERROR", 0, 0, -1, null);

    private final LinkedBlockingDeque<FileBlock> deque = new LinkedBlockingDeque<>();
    private final LinkedBlockingDeque<ByteBuffer> buffers;
    private final List<RemoteFile> files;
    private final Directory localDir;
    private final Directory remoteDir;
    private final int operateThreadCount;
    /** 断点续传：本地源路径 → 已确认完成的字节偏移 */
    private final Map<String, Long> checkpoints;
    private final AtomicLong completedBytes = new AtomicLong(0);
    private int fileIndex = -1;
    /** 仍在工作的发送通道数：某条通道断开只递减，归零才中断整个传输 */
    private final java.util.concurrent.atomic.AtomicInteger activeChannels;
    /** 待发队列的缓冲块是否已回收（{@link #recycleAllBuffer()} 的幂等标记，多通道同时断开会被调多次） */
    private boolean buffersRecycled = false;
    /** 递归展开后的完整待传清单（含子目录内容）。由 HFXService 在握手前设置，避免重复遍历文件系统 */
    private List<RemoteFile> expandedFiles;
    /**
     * 本地源路径 → 传输路径。由 HFXService 在握手前设置：
     * 握手清单、进度总量、校验清单与文件块都再用同一份映射，
     * 避免两处各自调用 generateTransferPath 时不一致（已清洗撞车的名字会在那里加序号去重）。
     */
    private Map<String, String> transferPaths;

    public ReadFileCall(LinkedBlockingDeque<ByteBuffer> buffers, List<RemoteFile> files, Directory localDir, Directory remoteDir, int operateThreadCount, Map<String, Long> checkpoints) {
        this.buffers = buffers;
        this.files = files;
        this.localDir = localDir;
        this.remoteDir = remoteDir;
        this.operateThreadCount = operateThreadCount;
        this.checkpoints = checkpoints;
        this.activeChannels = new java.util.concurrent.atomic.AtomicInteger(operateThreadCount);
    }

    @Override
    public long getCompletedBytes() {
        return completedBytes.get();
    }

    /**
     * 设置递归展开后的完整待传清单。
     * <p>由 {@link HFXService#sendFiles} 在检查点握手前调用：握手清单、总字节数、
     * 校验清单都必须覆盖子目录内容，否则文件夹内的文件无法续传、不计入进度、不被校验。</p>
     */
    public void setExpandedFiles(List<RemoteFile> expandedFiles) {
        this.expandedFiles = expandedFiles;
    }

    /** 设置源路径 → 传输路径映射（由 {@link HFXService#sendFiles} 在握手前调用） */
    public void setTransferPaths(Map<String, String> transferPaths) {
        this.transferPaths = transferPaths;
    }

    /** 该文件对应的传输路径：优先用握手时确定的映射，未命中时退化为现算 */
    private String transferPath(RemoteFile file) {
        String mapped = transferPaths == null ? null : transferPaths.get(file.getPath());
        return mapped != null ? mapped : localDir.generateTransferPath(file.getPath(), remoteDir);
    }

    /**
     * 递归展开待传清单：目录项在前，其子项紧随其后（与实际读取顺序、fileIndex 分配顺序一致）。
     * <p>沿用原有的容错语义：不存在的顶层项跳过，无法列出的目录跳过其子树，不抛出异常。</p>
     */
    public List<RemoteFile> expandFileList() {
        List<RemoteFile> expanded = new ArrayList<>();
        for (RemoteFile file : files) {
            try {
                if (!fileExists(file.getPath())) {
                    continue;
                }
            } catch (Exception e) {
                continue;
            }
            collect(file, expanded);
        }
        return expanded;
    }

    private void collect(RemoteFile file, List<RemoteFile> out) {
        out.add(file);
        if (!file.isDirectory()) {
            return;
        }
        List<RemoteFile> children;
        try {
            children = listFiles(file.getPath());
        } catch (Exception e) {
            return;
        }
        if (children != null) {
            for (RemoteFile child : children) {
                collect(child, out); // 递归遍历子文件夹
            }
        }
    }

    @Override
    public Void call() throws Exception {
        try {
            //清单已在握手阶段展开则直接复用，避免二次遍历文件系统
            List<RemoteFile> targets = expandedFiles != null ? expandedFiles : expandFileList();
            for (RemoteFile file : targets) {
                readToDeque(file);
            }
            for (int i = 0; i < operateThreadCount; i++) {
                deque.add(END_POINT);
            }
        } catch (Exception e) {
            //当发生读取错误时
            for (int i = 0; i < operateThreadCount; i++) {
                deque.add(READ_ERROR);
            }
            throw e;
        }
        return null;
    }

    private void readToDeque(RemoteFile file) throws Exception {
        fileIndex++;
        if (file.isDirectory()) {
            deque.add(new FileBlock(false,
                    fileIndex, transferPath(file),
                    file.lastModified(), 0, 0, null));
            return;
        }
        //RandomAccessFile randomAccessFile = new RandomAccessFile(file, "r");
        FileChannel channel = openFile(file.getPath());
        //异常路径（读抛错、buffers.take() 被中断）也必须关文件，否则 Android 侧会泄漏
        //ParcelFileDescriptor（跨进程 fd），每次失败漏一个
        try {
            long length = channel.size();
            long lastModified = file.lastModified();
            //断点续传：跳过已确认完成的字节（偏移为持久化单位，与块大小无关）。
            //持久化值可能来自不同的块大小配置，与接收端一致地对齐到当前块大小边界，
            //对齐后的整块从该边界重传，不多不漏
            long skipBytes = checkpoints.getOrDefault(file.getPath(), 0L);
            long alignedSkip = (skipBytes / FileBlock.BLOCK_SIZE) * FileBlock.BLOCK_SIZE;
            long remaining = length;
            if (alignedSkip > 0) {
                if (alignedSkip >= length) {
                    //整个文件已传完（或文件被改动变小），无需再发送任何块，接收方保留现有文件。
                    //进度按文件大小计入，否则本端进度永远到不了 100%
                    completedBytes.addAndGet(length);
                    return;
                }
                channel.position(alignedSkip);
                remaining -= alignedSkip;
                completedBytes.addAndGet(alignedSkip);
            }
            if (length == 0) {
                ByteBuffer buffer = buffers.take();
                buffer.clear();
                buffer.limit(0);
                deque.add(new FileBlock(true,
                        fileIndex, transferPath(file),
                        lastModified, length, 0, buffer));
                return;
            }
            //起始块索引：从对齐后的字节位置对应的块开始
            int i = (int) (alignedSkip / FileBlock.BLOCK_SIZE);
            while (remaining > 0) {
                int blkSize = (int) Math.min(remaining, FileBlock.BLOCK_SIZE);
                ByteBuffer buffer = buffers.take();
                buffer.clear();
                buffer.limit(blkSize);
                int read;
                while (buffer.hasRemaining()) {
                    read = channel.read(buffer);
                    if (read < 0) {
                        //源文件在 size() 之后被截断：必须抛错，否则 hasRemaining() 恒为 true 导致死循环
                        throw new IOException("source file shrank while reading: " + file.getPath());
                    }
                }
                deque.add(new FileBlock(true,
                        fileIndex, transferPath(file),
                        lastModified, length, i, buffer));
                completedBytes.addAndGet(blkSize);
                remaining -= blkSize;
                i++;
            }
        } finally {
            try {
                closeFile();
            } catch (Exception e) {
                //关闭失败不能掩盖原始异常（与 WriteFileCall.closeCurrentFile 一致）
                e.printStackTrace();
            }
        }
    }

    public void recycleBuffer(ByteBuffer buffer) {
        //null 表示「这个块没占缓冲池」（文件夹块与 END_POINT 等标记块，data 恒为 null）。
        //LinkedBlockingDeque 不接受 null（add 直接抛 NPE），放进去也会让池里出现空洞
        if (buffer != null) {
            buffers.add(buffer);
        }
    }

    public FileBlock takeBlock() throws InterruptedException {
        return deque.take();
    }

    //当对方写入时发生错误时
    public void shutdownByWriteError() {
        recycleAllBuffer();
        for (int i = 0; i < operateThreadCount; i++) {
            deque.addFirst(WRITE_ERROR);
        }
    }

    /**
     * 单条通道断开。
     * <p>原实现是「一断全断」：任意通道异常就向队列塞崩溃数量的 INTERRUPT，所有通道一起停。
     * 现在改为按存活通道计数——只有最后一条通道也断了，才真正中断整个传输；
     * 否则剩余通道继续消费队列，传输照常完成（多通道冗余）。</p>
     *
     * @return true 表示已无可工作的通道，调用方应终止整个传输；false 表示还有其他通道在跑
     */
    public boolean onChannelBroken() {
        int remaining = activeChannels.decrementAndGet();
        if (remaining > 0) {
            //还有其他通道：只回收这一条已取走但未归还的缓冲，队列继续供给
            return false;
        }
        //最后一条通道也断了：回收队列并通知剩余线程退出
        recycleAllBuffer();
        for (int i = 0; i < operateThreadCount; i++) {
            deque.addFirst(INTERRUPT);
        }
        return true;
    }

    /**
     * 保留旧入口以兼容既有调用点：等价于「这条通道断开」，
     * 但不再无条件中断全体，而是按存活计数判断。
     */
    public void shutdownByConnectionBreak() {
        onChannelBroken();
    }

    /** 当前仍在工作的通道数 */
    public int getActiveChannels() {
        return activeChannels.get();
    }

    /**
     * 回收待发队列里所有尚未被发送线程取走的缓冲块。
     * <p><b>必须幂等 + 回收后清空队列</b>：本方法由 {@link #shutdownByWriteError()} /
     * {@link #shutdownByConnectionBreak()} 调用，而后者会被**每个** {@code SendFileCall} 的 catch
     * 各调一次——多通道同时断开时必然调用多次。只遍历不清理，第二次就会把同一批块重复归还：
     * 池里出现重复引用后，下一次传输可能把同一块内存同时交给两个分块使用（数据错乱），
     * Android 侧 {@code NativeMemory.freeBuffer} 是裸 {@code free()}，
     * 重复项还会让 {@code HFXServer.disconnect()} / {@code DroidHFXClient.freeBuffers()} 触发原生 double free。</p>
     * <p>清空队列同样必要：残留块会被发送线程再 {@code takeBlock()} 取走一次，
     * 而它的缓冲块已经归还（可能已被别的线程复用）→ 两个分块共用一块内存。</p>
     */
    private synchronized void recycleAllBuffer() {
        //幂等：已在第一次调用里回收过了，重复调用不得再入池
        if (buffersRecycled) {
            return;
        }
        buffersRecycled = true;
        for (FileBlock fileBlock : deque) {
            if (fileBlock.data != null) {
                recycleBuffer(fileBlock.data);
            }
        }
        //连同标记块（data 为 null）一起清掉：调用方紧接着会用 addFirst 补上自己那种标记
        deque.clear();
    }

    protected abstract boolean fileExists(String path) throws Exception;

    protected abstract List<RemoteFile> listFiles(String path) throws Exception;

    protected abstract FileChannel openFile(String path) throws Exception;

    protected abstract void closeFile() throws Exception;

}