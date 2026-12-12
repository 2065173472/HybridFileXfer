/**
 * This program is free software: redistribute it and/or modify it under GPLv3+.
 * See <https://www.gnu.org/licenses/> for full license details.
 */
package top.weixiansen574.hybridfilexfer;

import top.weixiansen574.hybridfilexfer.core.Utils;
import top.weixiansen574.hybridfilexfer.core.bean.TrafficInfo;
import top.weixiansen574.hybridfilexfer.core.callback.ClientCallBack;
import top.weixiansen574.hybridfilexfer.core.callback.ConnectServerCallback;
import top.weixiansen574.hybridfilexfer.core.callback.TransferFileCallback;
import top.weixiansen574.hybridfilexfer.jdkcore.JdkHFXClient;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Main {
    /** -x/--checksum：无值开关，请求服务端在传输完成后执行 MD5 文件校验（结果由服务端回传） */
    private static final String ARG_CHECKSUM = "-x";
    /** --resume-policy=strict|lenient|aggressive：断点续传匹配严格度 */
    private static final String ARG_RESUME_POLICY = "-rp";
    /** --verbose-checkpoint：打印检查点匹配细节 */
    private static final String ARG_VERBOSE_CKPT = "-vc";
    /** --clear-checkpoints：清空本机全部检查点后退出 */
    private static final String ARG_CLEAR_CKPT = "-cc";
    /** --on-exists=skip|skip-any|overwrite|strict：目标已存在时的处理策略 */
    private static final String ARG_ON_EXISTS = "-oe";
    /** --verbose-exists：打印「目标已存在」判定细节 */
    private static final String ARG_VERBOSE_EXISTS = "-ve";

    private static final ConnectServerCallback connectServerCallback = new ConnectServerCallback() {
        @Override
        public void onConnectingControlChannel(String address, int port) {
            Strings.printf("connecting_control_channel", address);
        }

        @Override
        public void onVersionMismatch(int localVersion, int remoteVersion) {
            Strings.printf("version_mismatch", localVersion, remoteVersion);
        }

        @Override
        public void onConnectControlFailed() {
            Strings.printf("connect_control_failed");
        }

        @Override
        public void onConnectingTransferChannel(String name, InetAddress inetAddress, InetAddress bindAddress) {
            Strings.printf("connecting_transfer_channel", name, inetAddress.getHostAddress(),
                    bindAddress == null ? "null" : bindAddress.getHostAddress());
        }

        @Override
        public void onConnectTransferChannelFailed(String name, InetAddress inetAddress, Exception e) {
            Strings.printf("connect_transfer_failed", name, inetAddress.getHostAddress(), e.toString());
        }

        @Override
        public void onOOM(int createdBuffers, int requiredBuffers, long maxMemoryMB, String osArch) {
            Strings.printf("out_of_memory", createdBuffers, requiredBuffers, maxMemoryMB);
            if (osArch != null && !osArch.contains("64")) {
                Strings.printf("java_32bit_warning");
            }
        }

        @Override
        public void onRemoteOOM() {
            Strings.printf("remote_out_of_memory");
        }

        @Override
        public void onConnectSuccess(List<String> channelNames) {
            Strings.printf("connect_success");
        }
    };

    private static final ClientCallBack clientCallBack = new ClientCallBack() {
        @Override
        public void onReceiving() {
            Strings.printf("receiving_files");
        }

        @Override
        public void onSending() {
            Strings.printf("sending_files");
        }

        @Override
        public void onExit() {
            Strings.printf("client_exit");
        }

        @Override
        public void onFileUploading(String iName, String path, long targetSize, long totalSize) {

        }

        @Override
        public void onFileDownloading(String iName, String path, long targetSize, long totalSize) {

        }

        @Override
        public void onSpeedInfo(List<TrafficInfo> trafficInfoList) {

        }

        @Override
        public void onTransferStarted(long totalBytes, int totalFiles) {
            Strings.printf("transfer_started", Utils.formatFileSize(totalBytes), totalFiles);
        }

        @Override
        public void onOverallProgress(long completedBytes, long totalBytes) {
            int percent = totalBytes <= 0 ? 0 : (int) (completedBytes * 100 / totalBytes);
            if (percent > 100) {
                percent = 100;
            }
            //\r 覆盖同一行，实现单行进度刷新
            System.out.printf("\r进度: %d%% (%s / %s)   ", percent,
                    Utils.formatFileSize(completedBytes), Utils.formatFileSize(totalBytes));
        }

        @Override
        public void onChannelComplete(String iName, long traffic, long time) {
            Strings.printf("channel_complete", iName, time == 0 ? "∞" : Utils.formatSpeed(traffic / time * 1000));
        }

        @Override
        public void onChannelError(String iName, int errorType, String message) {
            switch (errorType) {
                case TransferFileCallback.ERROR_TYPE_EXCEPTION:
                    Strings.printf("channel_error_exception", iName, message);
                    break;
                case TransferFileCallback.ERROR_TYPE_INTERRUPT:
                    Strings.printf("channel_error_interrupt", iName);
                    break;
                case TransferFileCallback.ERROR_TYPE_READ_ERROR:
                    Strings.printf("channel_error_read", iName);
                    break;
                case TransferFileCallback.ERROR_TYPE_WRITE_ERROR:
                    Strings.printf("channel_error_write", iName);
                    break;
            }
        }

        @Override
        public void onReadFileError(String message) {
            Strings.printf("file_read_error", message);
        }

        @Override
        public void onWriteFileError(String message) {
            Strings.printf("file_write_error", message);
        }

        @Override
        public void onComplete(boolean isUpload, long traffic, long time) {
            //time 为 0（极快完成或续传整文件跳过）时不能直接相除，否则回调里抛 ArithmeticException
            //会沿着 sendFiles/receiveFiles 冒泡到 start()，客户端直接带栈退出
            String speed = time == 0 ? "∞" : Utils.formatSpeed(traffic / time * 1000);
            if (isUpload) {
                Strings.printf("upload_complete", speed, Utils.formatTime(time), Utils.formatFileSize(traffic));
            } else {
                Strings.printf("download_complete", speed, Utils.formatTime(time), Utils.formatFileSize(traffic));
            }
            //传输完成后的可选项：连接时加 -x/--checksum，由服务端在传输完成后自动校验
            System.out.println("如需校验文件完整性，连接时加 -x/--checksum 参数，或在手机端传输界面点击“MD5 校验”。");
        }

        @Override
        public void onFileChecksumComplete(boolean passed, List<String> mismatchFiles) {
            System.out.println();
            if (passed) {
                System.out.println("MD5 校验通过 ✓");
                return;
            }
            System.out.println("MD5 校验失败：" + mismatchFiles.size() + " 个文件内容不一致或缺失 ✗（建议重新传输）");
            int shown = Math.min(mismatchFiles.size(), 20);
            for (int i = 0; i < shown; i++) {
                System.out.println("    " + mismatchFiles.get(i));
            }
            if (mismatchFiles.size() > shown) {
                System.out.println("    …（其余 " + (mismatchFiles.size() - shown) + " 个省略）");
            }
        }

        @Override
        public void onIncomplete() {
            Strings.printf("transfer_failed");
        }
    };

    /** 本补丁的构建标识，用于一眼确认是否已替换成 DaJi 版本 */
    public static final String DAJI_BUILD_ID = "DaJi-2026.12.12-B";

    /** 每次启动都打印的版本横幅，避免与旧 jar 混淆 */
    private static void printBuildBanner() {
        System.out.println("==============================================");
        System.out.println("  " + Strings.get("version"));
        System.out.println("  BUILD  : " + DAJI_BUILD_ID);
        System.out.println("  " + Strings.get("banner_features"));
        System.out.println("  " + Strings.get("banner_params"));
        System.out.println("==============================================");
    }

    /**主函数*/
    public static void main(String[] args) throws Exception {
        Map<String, String> paramMap = new HashMap<>();
        parseArguments(paramMap, args);

        //除 -h/-v 之外的任何启动都打印横幅，确保看得出用的是哪个 jar
        if (!paramMap.containsKey("-h") && !paramMap.containsKey("-v")) {
            printBuildBanner();
        }

        // 打印版本号
        if (paramMap.containsKey("-v")) {
            Strings.printf("version");
            System.out.println("  BUILD  : " + DAJI_BUILD_ID);
            System.out.println("  FEATURES: on-exists=skip | resume-policy=lenient | verbose 开关可用");
            return;
        }

        // 打印帮助
        if (paramMap.containsKey("-h") || paramMap.isEmpty()) {
            Strings.printf("help_pages");
            return;
        }

        // --clear-checkpoints：清空本机全部检查点后退出（不需要连接手机）
        if (paramMap.containsKey(ARG_CLEAR_CKPT)) {
            top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager ckptMgr =
                    new top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager();
            java.io.File ckptFile = new java.io.File(
                    new java.io.File(System.getProperty("user.home"), ".hybridfilexfer"),
                    "checkpoints.json");
            int before = ckptMgr.countCheckpoints();
            if (ckptFile.exists() && !ckptFile.delete()) {
                System.out.println("无法删除检查点文件：" + ckptFile.getAbsolutePath());
                return;
            }
            System.out.println("已清空检查点 " + before + " 条，文件：" + ckptFile.getAbsolutePath());
            return;
        }

        // --resume-policy / --verbose-checkpoint 在连接前生效
        String policyArg0 = paramMap.get(ARG_RESUME_POLICY);
        if (policyArg0 != null) {
            try {
                top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager.policy =
                        top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager.Policy
                                .valueOf(policyArg0.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                System.out.println("无效的 --resume-policy 值：" + policyArg0
                        + "（可选：strict / lenient / aggressive），已使用默认 lenient");
            }
        }
        if (paramMap.containsKey(ARG_VERBOSE_CKPT)) {
            top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager.verbose = true;
            System.out.println("[checkpoint] 详细输出已开启，策略="
                    + top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager.policy);
        }

        // --on-exists：目标已存在时的处理策略
        String onExists = paramMap.get(ARG_ON_EXISTS);
        if (onExists != null) {
            switch (onExists.trim().toLowerCase()) {
                case "skip":
                case "same-size":
                    top.weixiansen574.hybridfilexfer.core.WriteFileCall.existsPolicy =
                            top.weixiansen574.hybridfilexfer.core.WriteFileCall.ExistsPolicy.SKIP_SAME_SIZE;
                    break;
                case "skip-any":
                case "always":
                    top.weixiansen574.hybridfilexfer.core.WriteFileCall.existsPolicy =
                            top.weixiansen574.hybridfilexfer.core.WriteFileCall.ExistsPolicy.SKIP_ALWAYS;
                    break;
                case "strict":
                case "same-size-mtime":
                    top.weixiansen574.hybridfilexfer.core.WriteFileCall.existsPolicy =
                            top.weixiansen574.hybridfilexfer.core.WriteFileCall.ExistsPolicy.SKIP_SAME_SIZE_MTIME;
                    break;
                case "overwrite":
                    top.weixiansen574.hybridfilexfer.core.WriteFileCall.existsPolicy =
                            top.weixiansen574.hybridfilexfer.core.WriteFileCall.ExistsPolicy.OVERWRITE;
                    break;
                default:
                    System.out.println("无效的 --on-exists 值：" + onExists
                            + "（可选：skip / skip-any / strict / overwrite），已使用默认 skip");
            }
        }
        if (paramMap.containsKey(ARG_VERBOSE_EXISTS)) {
            top.weixiansen574.hybridfilexfer.core.WriteFileCall.verboseExists = true;
            System.out.println("[exists] 判定细节已开启，策略="
                    + top.weixiansen574.hybridfilexfer.core.WriteFileCall.existsPolicy);
        }

        // 解析命令行参数
        final String connect = paramMap.get("-c");
        String homeDir = paramMap.get("-d");  //因为会修改为默认位置，所以不可以设置为不可变变量
        final String device = paramMap.get("-s");

        // 指定默认目录
        if (homeDir == null) {
            homeDir = "/";
        }

        // 未指定连接方式时显示 help Page
        if (connect == null || connect.isEmpty()) {
            System.err.println(Strings.get("control_chanel_null"));
            Strings.printf("see_help");
            return;
        }

        // 设置服务器地址
        final String serverAddress;
        if (connect.equals("adb")) {
            if (executeAdbForwardCommand(5740, device)) {
                System.out.println(Strings.get("adb_forward_succeed"));
                serverAddress = "127.0.0.1";
            } else {
                return;
            }
        } else {
            serverAddress = connect;
        }

        JdkHFXClient hfxClient = new JdkHFXClient(serverAddress, 5740, homeDir);
        //-x/--checksum：告知服务端本轮传输后执行 MD5 校验（服务端发起、本端应答并收结果）
        hfxClient.requestChecksumOnTransfer = paramMap.containsKey(ARG_CHECKSUM);
        //--resume-policy：断点续传匹配严格度（strict / lenient / aggressive）
        String policyArg = paramMap.get(ARG_RESUME_POLICY);
        if (policyArg != null) {
            try {
                top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager.policy =
                        top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager.Policy
                                .valueOf(policyArg.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                System.out.println("无效的 --resume-policy 值：" + policyArg
                        + "（可选：strict / lenient / aggressive），已使用默认 lenient");
            }
        }
        //--verbose-checkpoint：打印检查点匹配细节
        if (paramMap.containsKey(ARG_VERBOSE_CKPT)) {
            top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager.verbose = true;
            System.out.println("[checkpoint] 详细输出已开启，策略=" 
                    + top.weixiansen574.hybridfilexfer.jdkcore.JdkCheckpointManager.policy);
        }
        if (hfxClient.connect(connectServerCallback)) {
            hfxClient.start(clientCallBack);
        }
    }

    /**
     * 将所有命令行标签转化为 String 键值对
     * @param paramMap 参数键值对
     * @param args 所有命令行参数
     * @author nlsdt 2025-7-15
     */
    private static void parseArguments(Map<String, String> paramMap, String[] args) {
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];

            if (arg.startsWith("-")) {


                String value = null;
                String key = arg;
                //无值开关：不能把下一个参数当作它的值吞掉
                boolean flagOnly = arg.equals(ARG_CHECKSUM) || arg.equals("--checksum")
                        || arg.equals(ARG_VERBOSE_CKPT) || arg.equals("--verbose-checkpoint")
                        || arg.equals(ARG_CLEAR_CKPT) || arg.equals("--clear-checkpoints")
                        || arg.equals(ARG_VERBOSE_EXISTS) || arg.equals("--verbose-exists");

                // 有等号拆为键值对
                if (arg.contains("=")) {
                    final int eqPos = arg.indexOf('=');
                    if (eqPos < arg.length() - 1) {
                        value = arg.substring(eqPos + 1);
                    }
                    key = arg.substring(0, eqPos);
                }   // 无等号获取下一个参数为值，跳过下一个参数（无值开关除外）
                else if (!flagOnly && i + 1 < args.length && !args[i + 1].startsWith("-")) {
                    value = args[i + 1];
                    i++;
                }

                // 长参数短参数转换

                switch (key){
                    case "--connect":       key = "-c"; break;
                    case "--switch-device": key = "-s"; break;
                    case "--dir":           key = "-d"; break;
                    case "--help":          key = "-h"; break;
                    case "--version":       key = "-v"; break;
                    case "--checksum":      key = ARG_CHECKSUM; break;
                    case "--resume-policy": key = ARG_RESUME_POLICY; break;
                    case "--verbose-checkpoint": key = ARG_VERBOSE_CKPT; break;
                    case "--clear-checkpoints":  key = ARG_CLEAR_CKPT; break;
                    case "--on-exists":      key = ARG_ON_EXISTS; break;
                    case "--verbose-exists": key = ARG_VERBOSE_EXISTS; break;
                    case "-c":
                    case "-s":
                    case "-d":
                    case "-h":
                    case "-v":
                    case ARG_CHECKSUM:
                    case ARG_RESUME_POLICY:
                    case ARG_VERBOSE_CKPT:
                    case ARG_CLEAR_CKPT:
                    case ARG_ON_EXISTS:
                    case ARG_VERBOSE_EXISTS:
                        break;
                    default: // 非法参数处理
                        if (arg.startsWith("-")) {
                            Strings.printf("unknown_option", key);
                        } else {
                            Strings.printf("invalid_argument", key);
                        }
                        Strings.printf("see_help");
                        System.exit(1);
                }
                paramMap.put(key, value);
            }
        }
    }

    public static boolean executeAdbForwardCommand(int port, String device) {
        try {
            // 获取当前jar包所在的目录
            String jarDirectory = System.getProperty("user.dir");

            // 执行 adb version 命令来检查 adb 是否在环境变量中
            Process process = Runtime.getRuntime().exec("adb version");
            int exitCode = process.waitFor();

            // 如果 adb version 执行成功，则说明 adb 已在环境变量中
            String adbPath;
            if (exitCode == 0) {
                adbPath = "adb"; // 环境变量中找到adb
            } else {
                adbPath = "./adb"; // 如果没有找到adb，使用当前目录下的 adb
            }

            // 构建adb forward命令
            StringBuilder adbCommand = new StringBuilder();
            adbCommand.append(adbPath);

            if (device != null) {
                adbCommand.append(" -s ").append(device);
            }
            adbCommand.append(" forward tcp:");
            adbCommand.append(port);
            adbCommand.append(" tcp:");
            adbCommand.append(port);

            // 执行adb forward命令
            Process forwardProcess = Runtime.getRuntime().exec(adbCommand.toString(), null, new File(jarDirectory));
            BufferedReader errorReader = new BufferedReader(new InputStreamReader(forwardProcess.getErrorStream()));
            String l;
            while ((l = errorReader.readLine()) != null) {
                System.err.println(l);
            }

            // 读取adb forward命令执行的输出
            BufferedReader reader = new BufferedReader(new InputStreamReader(forwardProcess.getInputStream()));
            String line;
            while ((line = reader.readLine()) != null) {
                System.out.println("adb:" + line);
            }

            // 等待命令执行完成
            int forwardExitCode = forwardProcess.waitFor();
            return forwardExitCode == 0;

        } catch (IOException | InterruptedException e) {
            e.printStackTrace();
            return false; // 执行失败
        }
    }

}
