package qltkcloud.agent;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Exact Java port of OrangeRarity.cs for evaluating orange equipment rarity and item roles.
 */
public final class OrangeRarity {

    public static final class EvalResult {
        public final String statsDisplay;
        public final String rarityDisplay;
        public final String roleDisplay;
        public final int roleCode; // 0=Unknown, 1=Công, 2=Thủ, 3=Hồi, 4=4D

        public EvalResult(String statsDisplay, String rarityDisplay, String roleDisplay, int roleCode) {
            this.statsDisplay = statsDisplay;
            this.rarityDisplay = rarityDisplay;
            this.roleDisplay = roleDisplay;
            this.roleCode = roleCode;
        }
    }

    private static final int[] LEVELS = {5, 15, 25, 35, 45, 55, 65, 75, 85, 95, 105, 115, 125, 135};

    private static final int[][] MU_PSXT = {
        {1200, 800, 200}, {1500, 1000, 200}, {1800, 1200, 200}, {2100, 1400, 200},
        {2500, 1600, 300}, {2800, 1800, 300}, {3100, 2000, 300}, {3400, 2200, 400},
        {3800, 2400, 400}, {4100, 2600, 400}, {4400, 2800, 500}, {4800, 3000, 540},
        {5100, 3200, 560}, {5400, 3300, 500}
    };
    private static final int[][] MU_CBST = {
        {1100, 700, 200}, {1300, 900, 200}, {1600, 1100, 200}, {1900, 1300, 200},
        {2300, 1500, 300}, {2600, 1700, 300}, {2900, 1900, 300}, {3200, 2100, 400},
        {3600, 2300, 400}, {3900, 2500, 400}, {4200, 2700, 500}, {4500, 2900, 540},
        {4800, 3100, 560}, {5100, 3300, 500}
    };
    private static final int[][] AO_PSXT = {
        {1000, 700, 300}, {1200, 800, 500}, {1400, 800, 700}, {1600, 900, 900},
        {1800, 1200, 1000}, {2100, 1400, 1000}, {2300, 1600, 1000}, {2500, 1800, 1100},
        {2700, 2100, 1100}, {2900, 2500, 1200}, {3200, 2800, 1200}, {3300, 3100, 1300},
        {3500, 3300, 1300}, {3700, 3500, 1400}
    };
    private static final int[][] AO_CBST = {
        {1000, 600, 300}, {1100, 700, 500}, {1300, 700, 700}, {1500, 900, 800},
        {1700, 1200, 900}, {2000, 1400, 900}, {2100, 1600, 900}, {2300, 1800, 1000},
        {2500, 2100, 1000}, {2700, 2500, 1100}, {3000, 2800, 1100}, {3300, 3100, 1200},
        {3500, 3300, 1200}, {3700, 3500, 1500}
    };
    private static final int[][] VAY_PSXT = {
        {1800, 500, 200}, {2000, 600, 300}, {2300, 600, 300}, {2500, 700, 400},
        {2800, 700, 400}, {3200, 800, 500}, {3400, 800, 500}, {3700, 900, 600},
        {3900, 900, 600}, {4200, 1000, 700}, {4600, 1000, 700}, {4800, 1100, 800},
        {5100, 1100, 800}, {5300, 1200, 900}
    };
    private static final int[][] QUAN_CBST = {
        {1700, 400, 200}, {1900, 500, 300}, {2200, 600, 300}, {2400, 600, 400},
        {2700, 600, 400}, {3000, 700, 500}, {3300, 700, 500}, {3500, 800, 600},
        {3800, 800, 600}, {4000, 900, 700}, {4400, 900, 700}, {4600, 1000, 800},
        {4900, 1000, 800}, {5100, 1100, 900}
    };
    private static final int[][] GANG_DAME_PSXT = {
        {1200, 200, 200}, {1500, 300, 200}, {1800, 300, 200}, {2100, 400, 200},
        {2500, 400, 300}, {2800, 500, 300}, {3100, 500, 300}, {3400, 600, 400},
        {3800, 600, 400}, {4100, 700, 400}, {4400, 700, 500}, {4800, 800, 540},
        {5100, 800, 560}, {5400, 900, 500}
    };
    private static final int[][] GANG_DAME_CBST = {
        {1100, 200, 200}, {1300, 300, 200}, {1600, 300, 200}, {1900, 400, 200},
        {2300, 400, 300}, {2600, 500, 300}, {2900, 500, 300}, {3200, 600, 400},
        {3600, 600, 400}, {3900, 700, 400}, {4200, 700, 500}, {4500, 800, 540},
        {4800, 800, 560}, {5100, 900, 500}
    };
    private static final int[][] GANG_DAME_VL = {
        {1200, 700, 700}, {1500, 1000, 1000}, {1800, 1200, 1200}, {2100, 1400, 1400},
        {2500, 1600, 1600}, {2800, 1800, 1800}, {3100, 2000, 2000}, {3400, 2100, 2100},
        {3800, 2300, 2300}, {4100, 2500, 2500}, {4400, 2800, 2800}, {4800, 2900, 2900},
        {5100, 3100, 3100}, {5400, 3300, 3300}
    };
    private static final int[][] GANG_DC_4D = {
        {1000, 1000, 1000, 1000}, {1100, 1100, 1100, 1100}, {1300, 1300, 1300, 1300},
        {1500, 1500, 1500, 1500}, {1900, 1900, 1900, 1900}, {2000, 2000, 2000, 2000},
        {2200, 2200, 2200, 2200}, {2300, 2300, 2300, 2300}, {2500, 2500, 2500, 2500},
        {2700, 2700, 2700, 2700}, {3000, 3000, 3000, 3000}, null, null, null
    };
    private static final int[][] DC_1D = {
        {1900, 300}, {2100, 300}, {2300, 300}, {2700, 300},
        {3100, 300}, {3300, 400}, {3600, 400}, {3800, 500},
        {4100, 500}, {4400, 500}, {4800, 600}, {5000, 650},
        {5300, 675}, {5600, 680}
    };
    private static final int[][] DC_1D_HPMP = {
        {1400}, {1600}, {1800}, {2000}, {2200}, {2400}, {2600},
        {2800}, {3000}, {3200}, {3400}, {3600}, {3800}, {4000}
    };
    private static final int[][] GIAY_GANG_HOI = {
        {1200, 1200, 200, 200}, {1400, 1400, 300, 300}, {1600, 1600, 300, 300}, {1800, 1800, 400, 400},
        {2000, 2000, 400, 400}, {2200, 2200, 500, 500}, {2400, 2400, 500, 500}, {2600, 2600, 600, 600},
        {2800, 2800, 600, 600}, {3000, 3000, 700, 700}, {3200, 3200, 700, 700}, {3400, 3400, 800, 800},
        {3600, 3600, 800, 800}, {3800, 3800, 900, 900}
    };
    private static final int[][] GIAY_GANG_THU = {
        {1100, 900, 900}, {1300, 1000, 1000}, {1600, 1200, 1200}, {1900, 1400, 1400},
        {2300, 1600, 1600}, {2600, 1800, 1800}, {2900, 2000, 2000}, {3200, 2100, 2100},
        {3600, 2300, 2300}, {3900, 2500, 2500}, {4200, 2800, 2800}, {4500, 2900, 2900},
        {4800, 3100, 3100}, {5100, 3300, 3300}
    };
    private static final int[][] NHAN_DAME = {
        {1100, 1100, 200}, {1300, 1200, 200}, {1600, 1400, 200}, {1900, 1600, 200},
        {2300, 1800, 300}, {2600, 2100, 300}, {2900, 2300, 300}, {3200, 2500, 400},
        {3600, 2700, 400}, {3900, 2900, 400}, {4200, 3200, 500}, {4500, 3300, 540},
        {4800, 3500, 560}, {5100, 3700, 500}
    };
    private static final int[][] NHAN_VL = {
        {1100, 600, 600}, {1300, 700, 700}, {1600, 900, 900}, {1900, 1000, 1000},
        {2300, 1200, 1200}, {2600, 1400, 1400}, {2900, 1500, 1500}, {3200, 1600, 1600},
        {3600, 1800, 1800}, {3900, 2000, 2000}, {4200, 2200, 2200}, {4500, 2300, 2300},
        {4800, 2400, 2400}, {5100, 2600, 2600}
    };
    private static final int[][] NHAN_THU = {
        {1100, 700, 200}, {1300, 900, 300}, {1600, 1100, 300}, {1900, 1300, 400},
        {2300, 1500, 400}, {2600, 1700, 500}, {2900, 1900, 500}, {3200, 2100, 600},
        {3600, 2300, 600}, {3900, 2500, 700}, {4200, 2700, 700}, {4500, 2900, 800},
        {4800, 3100, 800}, {5100, 3300, 900}
    };

    private OrangeRarity() {
    }

    public static String fold(String s) {
        if (s == null || s.isEmpty()) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).toLowerCase(Locale.ROOT).replace('đ', 'd');
        StringBuilder sb = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (Character.getType(c) != Character.NON_SPACING_MARK) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String formatHundredths(int v) {
        if (v % 100 == 0) return String.valueOf(v / 100);
        if (v % 10 == 0) return (v / 100) + "." + ((v % 100) / 10);
        int rem = v % 100;
        return (v / 100) + "." + (rem < 10 ? "0" + rem : String.valueOf(rem));
    }

    private static int levelIndex(int lv) {
        for (int i = 0; i < LEVELS.length; i++) {
            if (LEVELS[i] == lv) return i;
        }
        return -1;
    }

    private static final class RowSelection {
        int[] maxRow;
        String roleText = "—";
        int roleCode = 0;
    }

    private static RowSelection selectMaxRow(
            String foldedName, int clazz, int lvIdx, List<Integer> vals,
            boolean hasHoi, boolean hasVl, boolean hasThu, boolean hasHp) {
        RowSelection res = new RowSelection();
        boolean validLv = lvIdx >= 0 && lvIdx < LEVELS.length;
        if (foldedName.startsWith("ao ") || foldedName.contains(" ao ")) {
            res.roleText = "Thủ";
            res.roleCode = 2;
            res.maxRow = validLv ? ((clazz == 2 || clazz == 3) ? AO_PSXT[lvIdx] : AO_CBST[lvIdx]) : null;
            return res;
        }
        if (foldedName.startsWith("vay ") || foldedName.contains(" vay ")) {
            res.roleText = "Thủ";
            res.roleCode = 2;
            res.maxRow = validLv ? VAY_PSXT[lvIdx] : null;
            return res;
        }
        if (foldedName.startsWith("quan ") || foldedName.contains(" quan ")) {
            res.roleText = "Thủ";
            res.roleCode = 2;
            res.maxRow = validLv ? QUAN_CBST[lvIdx] : null;
            return res;
        }
        if (foldedName.contains("mu ") || foldedName.startsWith("mu ") || foldedName.contains("non ") || foldedName.startsWith("non ")) {
            res.roleText = "Công";
            res.roleCode = 1;
            res.maxRow = validLv ? ((clazz == 2 || clazz == 3 || hasVl) ? MU_PSXT[lvIdx] : MU_CBST[lvIdx]) : null;
            return res;
        }
        if (foldedName.startsWith("giay ") || foldedName.contains(" giay ")) {
            if (hasHoi) {
                res.roleText = "Hồi";
                res.roleCode = 3;
                res.maxRow = validLv ? GIAY_GANG_HOI[lvIdx] : null;
                return res;
            }
            if (vals.size() >= 4) {
                res.roleText = "4D";
                res.roleCode = 4;
                res.maxRow = validLv ? GANG_DC_4D[lvIdx] : null;
                return res;
            }
            boolean looksLikeDame = !hasThu && vals.size() >= 2 && vals.get(1) <= 950;
            if (looksLikeDame) {
                res.roleText = "Công";
                res.roleCode = 1;
                res.maxRow = validLv ? ((clazz == 0 || clazz == 1) ? GANG_DAME_CBST[lvIdx] : GANG_DAME_PSXT[lvIdx]) : null;
                return res;
            }
            res.roleText = "Thủ";
            res.roleCode = 2;
            res.maxRow = validLv ? GIAY_GANG_THU[lvIdx] : null;
            return res;
        }
        if (foldedName.startsWith("day ") || foldedName.contains("day chuyen")) {
            if (hasHp && vals.size() <= 2) {
                res.roleText = "Thủ";
                res.roleCode = 2;
                res.maxRow = validLv ? DC_1D_HPMP[lvIdx] : null;
                return res;
            }
            if (vals.size() >= 3) {
                res.roleText = "4D";
                res.roleCode = 4;
                res.maxRow = validLv ? GANG_DC_4D[lvIdx] : null;
                return res;
            }
            res.roleText = "Công";
            res.roleCode = 1;
            res.maxRow = validLv ? DC_1D[lvIdx] : null;
            return res;
        }
        if (foldedName.startsWith("gang ") || foldedName.contains(" gang ")) {
            if (hasHoi) {
                res.roleText = "Hồi";
                res.roleCode = 3;
                res.maxRow = validLv ? GIAY_GANG_HOI[lvIdx] : null;
                return res;
            }
            if (vals.size() >= 4) {
                res.roleText = "4D";
                res.roleCode = 4;
                res.maxRow = validLv ? GANG_DC_4D[lvIdx] : null;
                return res;
            }
            if (hasThu && !hasVl) {
                res.roleText = "Thủ";
                res.roleCode = 2;
                res.maxRow = validLv ? GIAY_GANG_THU[lvIdx] : null;
                return res;
            }
            res.roleText = "Công";
            res.roleCode = 1;
            if (!validLv) return res;
            if (hasVl) {
                res.maxRow = GANG_DAME_VL[lvIdx];
                return res;
            }
            res.maxRow = (clazz == 2 || clazz == 3) ? GANG_DAME_PSXT[lvIdx] : GANG_DAME_CBST[lvIdx];
            return res;
        }
        if (foldedName.startsWith("nhan ") || foldedName.contains(" nhan ")) {
            if (hasThu) {
                res.roleText = "Thủ";
                res.roleCode = 2;
                res.maxRow = validLv ? NHAN_THU[lvIdx] : null;
                return res;
            }
            res.roleText = "Công";
            res.roleCode = 1;
            if (!validLv) return res;
            res.maxRow = hasVl ? NHAN_VL[lvIdx] : NHAN_DAME[lvIdx];
            return res;
        }
        if (foldedName.startsWith("kiem ") || foldedName.startsWith("dao ") || foldedName.startsWith("sung ")
                || foldedName.startsWith("gay ") || foldedName.startsWith("cung ") || foldedName.startsWith("chuy ")
                || foldedName.startsWith("song ") || foldedName.startsWith("phi tieu")) {
            res.roleText = "Công";
            res.roleCode = 1;
        }
        return res;
    }

    public static EvalResult evaluate(String name, int level, int tier, int clazz, String rawStats) {
        String folded = fold(name);
        if (rawStats == null || rawStats.isEmpty()) {
            RowSelection r = selectMaxRow(folded, clazz, -1, Collections.<Integer>emptyList(), false, false, false, false);
            return new EvalResult("—", "—", r.roleText, r.roleCode);
        }

        List<Integer> pctVals = new ArrayList<Integer>();
        List<Integer> flatHp = new ArrayList<Integer>();
        List<Integer> flatDef = new ArrayList<Integer>();
        List<Integer> flatOther = new ArrayList<Integer>();
        boolean hasHoi = false, hasVl = false, hasThu = false, hasHp = false;

        for (String tok : rawStats.split(",")) {
            if (tok.isEmpty()) continue;
            int colon = tok.indexOf(':');
            String tag = colon > 0 ? tok.substring(0, colon) : "d";
            String num = colon > 0 ? tok.substring(colon + 1) : tok;
            int v;
            try {
                v = Integer.parseInt(num);
            } catch (NumberFormatException e) {
                continue;
            }
            if (v <= 0) continue;
            if (tag.startsWith("F")) {
                String sub = tag.length() > 1 ? tag.substring(1) : "d";
                if ("m".equals(sub)) {
                    flatHp.add(v);
                    hasHp = true;
                } else if ("t".equals(sub)) {
                    flatDef.add(v);
                } else {
                    flatOther.add(v);
                }
            } else {
                pctVals.add(v);
                if ("h".equals(tag)) hasHoi = true;
                else if ("v".equals(tag)) hasVl = true;
                else if ("t".equals(tag)) hasThu = true;
                else if ("m".equals(tag)) hasHp = true;
            }
        }

        if (pctVals.isEmpty() && flatHp.isEmpty() && flatDef.isEmpty() && flatOther.isEmpty()) {
            RowSelection r = selectMaxRow(folded, clazz, -1, Collections.<Integer>emptyList(), false, false, false, false);
            return new EvalResult("—", "—", r.roleText, r.roleCode);
        }

        boolean isArmorOrPants = folded.startsWith("ao ") || folded.contains(" ao ")
                || folded.startsWith("vay ") || folded.contains(" vay ")
                || folded.startsWith("quan ") || folded.contains(" quan ");
        boolean isNecklace = folded.startsWith("day ") || folded.contains("day chuyen");

        List<Integer> evalVals = new ArrayList<Integer>(pctVals);
        for (int fv : flatOther) {
            if (fv > 0 && fv < 100) evalVals.add(fv * 100);
        }
        for (int fv : flatHp) {
            if (fv > 0 && fv < 100) evalVals.add(fv * 100);
            else if ((isArmorOrPants || isNecklace) && fv >= 100) evalVals.add(fv);
        }

        Comparator<Integer> desc = new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return Integer.compare(b, a);
            }
        };
        Collections.sort(evalVals, desc);

        RowSelection sel = selectMaxRow(folded, clazz, levelIndex(level), evalVals, hasHoi, hasVl, hasThu, hasHp);
        if (sel.maxRow != null && sel.maxRow.length > 0) {
            String statsDisplay;
            if (evalVals.isEmpty()) {
                statsDisplay = "—";
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < evalVals.size(); i++) {
                    if (i > 0) sb.append('-');
                    sb.append(formatHundredths(evalVals.get(i)));
                }
                statsDisplay = sb.toString();
            }
            if (tier > 0) {
                return new EvalResult(statsDisplay, "Đã +" + tier, sel.roleText, sel.roleCode);
            }
            double sumPct = 0.0;
            for (int i = 0; i < sel.maxRow.length; i++) {
                int actual = i < evalVals.size() ? evalVals.get(i) : 0;
                double ratio = Math.min(1.0, (double) actual / (double) sel.maxRow[i]);
                sumPct += ratio * 100.0;
            }
            double pct = Math.round((sumPct / sel.maxRow.length) * 10.0) / 10.0;
            String rarity = (pct == Math.floor(pct))
                    ? String.format(Locale.ROOT, "%.0f%%", pct)
                    : String.format(Locale.ROOT, "%.1f%%", pct);
            return new EvalResult(statsDisplay, rarity, sel.roleText, sel.roleCode);
        }

        List<String> parts = new ArrayList<String>();
        List<Integer> allFlat = new ArrayList<Integer>();
        allFlat.addAll(flatOther);
        allFlat.addAll(flatDef);
        allFlat.addAll(flatHp);
        Collections.sort(allFlat, desc);
        for (int fv : allFlat) parts.add(String.valueOf(fv));
        Collections.sort(pctVals, desc);
        for (int pv : pctVals) parts.add(formatHundredths(pv) + "%");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" / ");
            sb.append(parts.get(i));
        }
        String statsDisplay = sb.length() > 0 ? sb.toString() : "—";
        String rarityDisplay = tier > 0 ? ("Đã +" + tier) : "—";
        return new EvalResult(statsDisplay, rarityDisplay, sel.roleText, sel.roleCode);
    }
}
