package qltkcloud.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;

/**
 * Cross-platform CPU and RAM sampler: reads /proc/stat & /proc/meminfo natively on Linux/Ubuntu,
 * with OperatingSystemMXBean reflection fallback on Windows/macOS.
 */
public final class SystemMetrics {

    public static final class Snapshot {
        public final double cpuPercent;
        public final double usedGb;
        public final double totalGb;
        public final double ramPercent;

        public Snapshot(double cpuPercent, double usedGb, double totalGb, double ramPercent) {
            this.cpuPercent = cpuPercent;
            this.usedGb = usedGb;
            this.totalGb = totalGb;
            this.ramPercent = ramPercent;
        }
    }

    private long prevTotal = -1;
    private long prevIdle = -1;

    public Snapshot sample() {
        double cpu = readLinuxCpu();
        if (cpu < 0) cpu = readJvmCpu();
        double[] ram = readLinuxRam();
        if (ram == null) ram = readJvmRam();
        double usedGb = ram != null ? ram[0] : 0.0;
        double totalGb = ram != null ? ram[1] : 0.0;
        double ramPct = totalGb > 0 ? Math.min(100.0, Math.max(0.0, (usedGb / totalGb) * 100.0)) : 0.0;
        return new Snapshot(Math.min(100.0, Math.max(0.0, cpu)), usedGb, totalGb, ramPct);
    }

    private double readLinuxCpu() {
        File f = new File("/proc/stat");
        if (!f.isFile()) return -1;
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line = br.readLine();
            if (line == null || !line.startsWith("cpu ")) return -1;
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 5) return -1;
            long user = Long.parseLong(parts[1]);
            long nice = Long.parseLong(parts[2]);
            long sys = Long.parseLong(parts[3]);
            long idle = Long.parseLong(parts[4]);
            long iowait = parts.length > 5 ? Long.parseLong(parts[5]) : 0;
            long irq = parts.length > 6 ? Long.parseLong(parts[6]) : 0;
            long softirq = parts.length > 7 ? Long.parseLong(parts[7]) : 0;
            long steal = parts.length > 8 ? Long.parseLong(parts[8]) : 0;
            long idleAll = idle + iowait;
            long total = user + nice + sys + idleAll + irq + softirq + steal;
            if (prevTotal < 0) {
                prevTotal = total;
                prevIdle = idleAll;
                return 0.0;
            }
            long dTotal = total - prevTotal;
            long dIdle = idleAll - prevIdle;
            prevTotal = total;
            prevIdle = idleAll;
            if (dTotal <= 0) return 0.0;
            return ((double) (dTotal - dIdle) / (double) dTotal) * 100.0;
        } catch (Exception e) {
            return -1;
        }
    }

    private double[] readLinuxRam() {
        File f = new File("/proc/meminfo");
        if (!f.isFile()) return null;
        long totalKb = -1;
        long availKb = -1;
        long freeKb = -1;
        long buffersKb = 0;
        long cachedKb = 0;
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("MemTotal:")) totalKb = parseKb(line);
                else if (line.startsWith("MemAvailable:")) availKb = parseKb(line);
                else if (line.startsWith("MemFree:")) freeKb = parseKb(line);
                else if (line.startsWith("Buffers:")) buffersKb = parseKb(line);
                else if (line.startsWith("Cached:")) cachedKb = parseKb(line);
            }
        } catch (Exception e) {
            return null;
        }
        if (totalKb <= 0) return null;
        if (availKb < 0) {
            availKb = Math.max(0, freeKb) + buffersKb + cachedKb;
        }
        long usedKb = Math.max(0, totalKb - availKb);
        double gb = 1024.0 * 1024.0;
        return new double[]{usedKb / gb, totalKb / gb};
    }

    private static long parseKb(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 2) return 0;
        try {
            return Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private double readJvmCpu() {
        try {
            Object bean = ManagementFactory.getOperatingSystemMXBean();
            for (String mName : new String[]{"getCpuLoad", "getSystemCpuLoad"}) {
                try {
                    Method m = bean.getClass().getMethod(mName);
                    m.setAccessible(true);
                    Object v = m.invoke(bean);
                    if (v instanceof Number) {
                        double d = ((Number) v).doubleValue();
                        if (d >= 0) return d * 100.0;
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return 0.0;
    }

    private double[] readJvmRam() {
        try {
            Object bean = ManagementFactory.getOperatingSystemMXBean();
            long total = invokeLong(bean, "getTotalMemorySize", "getTotalPhysicalMemorySize");
            long free = invokeLong(bean, "getFreeMemorySize", "getFreePhysicalMemorySize");
            if (total > 0 && free >= 0) {
                double gb = 1024.0 * 1024.0 * 1024.0;
                return new double[]{(total - free) / gb, total / gb};
            }
        } catch (Exception ignored) {
        }
        return new double[]{0.0, 0.0};
    }

    private static long invokeLong(Object obj, String... names) {
        for (String name : names) {
            try {
                Method m = obj.getClass().getMethod(name);
                m.setAccessible(true);
                Object v = m.invoke(obj);
                if (v instanceof Number) return ((Number) v).longValue();
            } catch (Exception ignored) {
            }
        }
        return -1;
    }
}
