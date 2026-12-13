import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 相依模組換版前的靜態檢查：我們的模組（解開的 class 資料夾）對「舊版 jar」和「新版 jar」各解析一次，列出舊版有、新版沒有的東西。
 * <p>
 * 2026-12-04 啟動器「全部更新」把 Sodium 0.9.2 換成 0.9.3：ModelQuadView 的 getX… 全部改名成 sodium$getX（一建到有水的區塊就
 * NoSuchMethodError 崩潰），compileProgram 多了一個參數（寫實地形的掛鉤 Invalid descriptor 套不上）。這個工具會列出：
 * <ol>
 *   <li>REF / CLASS：我們的 class 直接呼叫、讀寫的方法、欄位、類別，新版找不到（執行到才崩潰的那種）</li>
 *   <li>MIXIN / METHOD / AT / SHADOW / ACCESSOR / INVOKER：mixin 的目標類別、注入的方法、@At 目標、@Shadow、@Accessor 新版找不到</li>
 *   <li>DESC：注入的方法名稱還在、但參數列變了（@Inject 的處理方法寫了目標參數時會 Invalid descriptor；改用 @Local(argsOnly = true)）</li>
 *   <li>最後列出每個被注入的方法在兩版之間位元組碼有沒有變（DIFF 的要自己看 @At 的位置、ordinal、區域變數還對不對）</li>
 * </ol>
 * 只能抓簽名層級的問題；著色器 include 的 uniform 排列（例如 0.9.3 的 u_CameraOffset）、行為改變還是要開遊戲測。
 * <p>
 * 用法（JDK 24 以上，用到 java.lang.classfile）：
 * <pre>
 *   jar xf build/libs/s1mp1e-26.3-0.1.0.jar   （解到某個資料夾 ours/）
 *   java ModCompat.java 舊版.jar[,舊版的其他.jar] 新版.jar[,…] ours [套件前綴，預設 net/caffeinemc/]
 *   例：Essential 要連同它帶的 Elementa、UniversalCraft 一起給，前綴 gg/essential/
 * </pre>
 * 舊版 jar 在啟動器的 %APPDATA%\.minecraft\s1mp1e-mods\.rollback\&lt;版本&gt;\ 有備份（「全部更新」換掉前的那一份）。
 */
public class ModCompat {
    static Map<String, byte[]> load(String jars) throws IOException {
        Map<String, byte[]> m = new HashMap<>();
        for (String jar : jars.split(",")) {
            try (ZipFile z = new ZipFile(jar)) {
                for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                    ZipEntry en = e.nextElement();
                    if (en.getName().endsWith(".class")) m.putIfAbsent(en.getName().substring(0, en.getName().length() - 6), z.getInputStream(en).readAllBytes());
                    else if (en.getName().startsWith("META-INF/jars/") && en.getName().endsWith(".jar")) nested(z.getInputStream(en).readAllBytes(), m);
                }
            }
        }
        return m;
    }

    /** 包在 jar 裡的 jar（Essential 的 Elementa、UniversalCraft 等） */
    static void nested(byte[] bytes, Map<String, byte[]> m) throws IOException {
        try (java.util.zip.ZipInputStream zi = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
            for (ZipEntry en; (en = zi.getNextEntry()) != null; ) {
                byte[] b = zi.readAllBytes();
                if (en.getName().endsWith(".class")) m.putIfAbsent(en.getName().substring(0, en.getName().length() - 6), b);
                else if (en.getName().startsWith("META-INF/jars/") && en.getName().endsWith(".jar")) nested(b, m);
            }
        }
    }

    static final ClassFile CF = ClassFile.of();
    static final Map<String, ClassModel> cacheO = new HashMap<>(), cacheN = new HashMap<>();
    static Map<String, byte[]> oldJ, newJ;
    static String PFX = "net/caffeinemc/";
    static final List<String> problems = new ArrayList<>();
    /** 被注入的方法（owner#名稱或名稱+描述）。 */
    static final Set<String> touched = new TreeSet<>();

    static ClassModel model(Map<String, byte[]> jar, Map<String, ClassModel> cache, String name) {
        if (!jar.containsKey(name)) return null;
        return cache.computeIfAbsent(name, k -> CF.parse(jar.get(k)));
    }

    /** 在 jar 裡的類別階層找成員（desc null = 任何描述）：找到回傳宣告它的類別；階層走出這幾個 jar（不算 java/）回傳 "EXT"；沒有回傳 null。 */
    static String resolve(Map<String, byte[]> jar, Map<String, ClassModel> cache, String owner, String name, String desc, boolean field) {
        Deque<String> q = new ArrayDeque<>(List.of(owner));
        Set<String> seen = new HashSet<>();
        boolean ext = false;
        while (!q.isEmpty()) {
            String c = q.poll();
            if (!seen.add(c)) continue;
            ClassModel cm = model(jar, cache, c);
            if (cm == null) {
                if (!c.startsWith("java/")) ext = true;
                continue;
            }
            if (field) {
                for (FieldModel f : cm.fields()) if (f.fieldName().equalsString(name) && (desc == null || f.fieldType().equalsString(desc))) return c;
            } else {
                for (MethodModel mm : cm.methods()) if (mm.methodName().equalsString(name) && (desc == null || mm.methodType().equalsString(desc))) return c;
            }
            cm.superclass().ifPresent(s -> q.add(s.asInternalName()));
            for (ClassEntry i : cm.interfaces()) q.add(i.asInternalName());
        }
        return ext ? "EXT" : null;
    }

    public static void main(String[] a) throws Exception {
        if (a.length < 3) {
            System.out.println("usage: java ModCompat.java old.jar[,more.jar] new.jar[,more.jar] ourClassesDir [packagePrefix]");
            return;
        }
        if (a.length > 3) PFX = a[3];
        oldJ = load(a[0]);
        newJ = load(a[1]);
        List<Path> files = new ArrayList<>();
        try (var s = Files.walk(Paths.get(a[2]))) {
            s.filter(p -> p.toString().endsWith(".class")).forEach(files::add);
        }
        int removed = 0;
        for (String c : oldJ.keySet()) if (!newJ.containsKey(c)) removed++;
        System.out.println("classes: old " + oldJ.size() + ", new " + newJ.size() + ", removed " + removed + "; ours " + files.size() + " (prefix " + PFX + ")");
        int mixins = 0;
        for (Path p : files) {
            ClassModel cm = CF.parse(Files.readAllBytes(p));
            String me = cm.thisClass().asInternalName();
            // (1) 常數池：直接呼叫、讀寫的成員和用到的類別
            for (PoolEntry pe : cm.constantPool()) {
                if (pe instanceof MemberRefEntry mr) {
                    String owner = mr.owner().asInternalName();
                    if (!owner.startsWith(PFX)) continue;
                    boolean field = pe instanceof FieldRefEntry;
                    String n = mr.name().stringValue(), d = mr.type().stringValue();
                    String inNew = resolve(newJ, cacheN, owner, n, d, field), inOld = resolve(oldJ, cacheO, owner, n, d, field);
                    if (inNew == null && inOld != null) problems.add("REF    " + me + " -> " + owner + "." + n + d);
                    else if (inNew == null && !newJ.containsKey(owner)) problems.add("CLASS  " + me + " -> missing " + owner);
                } else if (pe instanceof ClassEntry ce) {
                    String owner = ce.asInternalName();
                    if (owner.startsWith(PFX) && !newJ.containsKey(owner) && oldJ.containsKey(owner)) problems.add("CLASS  " + me + " -> removed " + owner);
                }
            }
            // (2) mixin
            List<String> targets = new ArrayList<>();
            for (Annotation an : annos(cm)) {
                if (!an.classSymbol().descriptorString().equals("Lorg/spongepowered/asm/mixin/Mixin;")) continue;
                for (AnnotationElement el : an.elements()) {
                    if (el.name().equalsString("value") && el.value() instanceof AnnotationValue.OfArray arr)
                        for (AnnotationValue v : arr.values())
                            if (v instanceof AnnotationValue.OfClass oc) {
                                String d = oc.className().stringValue();
                                targets.add(d.substring(1, d.length() - 1));
                            }
                    if (el.name().equalsString("targets") && el.value() instanceof AnnotationValue.OfArray arr)
                        for (AnnotationValue v : arr.values()) if (v instanceof AnnotationValue.OfString os) targets.add(os.stringValue().replace('.', '/'));
                }
            }
            if (targets.stream().noneMatch(t -> t.startsWith(PFX))) continue;
            mixins++;
            for (String t : targets)
                if (t.startsWith(PFX) && !newJ.containsKey(t)) problems.add("MIXIN  " + me + " target class missing in new: " + t + (oldJ.containsKey(t) ? " (was in old)" : ""));
            for (MethodModel mm : cm.methods()) checkMember(me, targets, mm.methodName().stringValue(), mm.methodType().stringValue(), annos(mm), false);
            for (FieldModel fm : cm.fields()) checkMember(me, targets, fm.fieldName().stringValue(), fm.fieldType().stringValue(), annos(fm), true);
        }
        System.out.println("mixins into the prefix: " + mixins);
        List<String> distinct = problems.stream().distinct().toList();
        System.out.println("== problems (" + distinct.size() + ")");
        distinct.forEach(System.out::println);
        System.out.println("== injected methods: bytecode old vs new");
        for (String t : touched) {
            int i = t.indexOf('#');
            String owner = t.substring(0, i), sel = t.substring(i + 1);
            String o = methodCode(oldJ, cacheO, owner, sel), n = methodCode(newJ, cacheN, owner, sel);
            System.out.println((o == null ? "OLD?  " : n == null ? "GONE  " : o.equals(n) ? "same  " : "DIFF  ") + owner.substring(owner.lastIndexOf('/') + 1) + "#" + sel);
        }
    }

    static String methodCode(Map<String, byte[]> jar, Map<String, ClassModel> cache, String owner, String sel) {
        ClassModel cm = model(jar, cache, owner);
        if (cm == null) return null;
        String name = sel, desc = null;
        int p = sel.indexOf('(');
        if (p >= 0) {
            name = sel.substring(0, p);
            desc = sel.substring(p);
        }
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        for (MethodModel mm : cm.methods()) {
            if (!mm.methodName().equalsString(name) || (desc != null && !mm.methodType().equalsString(desc))) continue;
            any = true;
            sb.append(mm.methodType().stringValue()).append('\n');
            mm.code().ifPresent(code -> {
                for (CodeElement ce : code) if (ce instanceof Instruction ins) sb.append(ins.opcode()).append(' ').append(describe(ins)).append('\n');
            });
        }
        return any ? sb.toString() : null;
    }

    static String describe(Instruction ins) {
        if (ins instanceof java.lang.classfile.instruction.InvokeInstruction ii) return ii.owner().asInternalName() + "." + ii.name().stringValue() + ii.type().stringValue();
        if (ins instanceof java.lang.classfile.instruction.FieldInstruction fi) return fi.owner().asInternalName() + "." + fi.name().stringValue() + ":" + fi.type().stringValue();
        if (ins instanceof java.lang.classfile.instruction.LoadInstruction li) return "slot " + li.slot();
        if (ins instanceof java.lang.classfile.instruction.StoreInstruction si) return "slot " + si.slot();
        if (ins instanceof java.lang.classfile.instruction.ConstantInstruction ci) return String.valueOf(ci.constantValue());
        if (ins instanceof java.lang.classfile.instruction.TypeCheckInstruction tc) return tc.type().asInternalName();
        if (ins instanceof java.lang.classfile.instruction.NewObjectInstruction no) return no.className().asInternalName();
        return "";
    }

    static Set<String> descriptors(Map<String, byte[]> jar, Map<String, ClassModel> cache, String owner, String name) {
        Set<String> s = new TreeSet<>();
        ClassModel cm = model(jar, cache, owner);
        if (cm != null) for (MethodModel mm : cm.methods()) if (mm.methodName().equalsString(name)) s.add(mm.methodType().stringValue());
        return s;
    }

    static void checkMember(String me, List<String> targets, String memberName, String memberDesc, List<Annotation> annotations, boolean field) {
        for (Annotation an : annotations) {
            String ad = an.classSymbol().descriptorString();
            String simple = ad.substring(ad.lastIndexOf('/') + 1, ad.length() - 1);
            List<String> methods = new ArrayList<>();
            List<String[]> ats = new ArrayList<>();
            String accessorName = null;
            for (AnnotationElement el : an.elements()) {
                String en = el.name().stringValue();
                if (en.equals("method")) collectStrings(el.value(), methods);
                if (en.equals("at")) collectAts(el.value(), ats);
                if (en.equals("value") && (simple.equals("Accessor") || simple.equals("Invoker")) && el.value() instanceof AnnotationValue.OfString os) accessorName = os.stringValue();
            }
            for (String t : targets) {
                if (!t.startsWith(PFX)) continue;
                if (simple.equals("Shadow")) {
                    String n = memberName.startsWith("shadow$") ? memberName.substring(7) : memberName;
                    String inNew = resolve(newJ, cacheN, t, n, memberDesc, field), inOld = resolve(oldJ, cacheO, t, n, memberDesc, field);
                    if (inNew == null) problems.add("SHADOW " + me + " " + (field ? "field " : "method ") + n + " " + memberDesc + " in " + t + (inOld != null ? " (was in old)" : " (not in old either)"));
                    // Mixin 只在目標類別本身找 @Shadow（不往父類別找）：新版搬到父類別也會失敗
                    else if (!"EXT".equals(inNew) && !inNew.equals(t) && t.equals(inOld))
                        problems.add("SHADOW " + me + " " + (field ? "field " : "method ") + n + " " + memberDesc + " moved from " + t + " up to " + inNew + " (Mixin shadows only the target's own members)");
                }
                if (simple.equals("Accessor") || simple.equals("Invoker")) {
                    String n = accessorName;
                    if (n == null) {
                        n = memberName.replaceFirst("^(get|set|is|call|invoke)", "");
                        if (!n.isEmpty()) n = Character.toLowerCase(n.charAt(0)) + n.substring(1);
                    }
                    boolean isField = simple.equals("Accessor");
                    String inNew = resolve(newJ, cacheN, t, n, null, isField), inOld = resolve(oldJ, cacheO, t, n, null, isField);
                    if (inNew == null) problems.add(simple.toUpperCase() + " " + me + "." + memberName + " -> " + t + "." + n + (inOld != null ? " (was in old)" : " (not in old either)"));
                    // Accessor/Invoker 只在目標類別本身找：新版搬到父類別也會失敗
                    else if (!"EXT".equals(inNew) && !inNew.equals(t) && t.equals(inOld))
                        problems.add(simple.toUpperCase() + " " + me + "." + memberName + " -> " + t + "." + n + " moved up to " + inNew + " (accessors see only the target's own members)");
                    // 名字還在，但型別／參數列變了（Invoker 的描述子就是目標方法的；Accessor 取 getter 回傳或 setter 參數的型別）
                    String exact = null;
                    if (isField) exact = memberDesc.startsWith("()") ? memberDesc.substring(2) : memberDesc.substring(1, memberDesc.indexOf(')'));
                    else if (!n.equals("<init>") && !n.equals("new")) exact = memberDesc;
                    if (inNew != null && !"EXT".equals(inNew) && exact != null && resolve(newJ, cacheN, t, n, exact, isField) == null)
                        problems.add(simple.toUpperCase() + " " + me + "." + memberName + " -> " + t + "." + n + " " + exact + " (name there, signature changed)");
                }
                for (String sel : methods) {
                    String name = sel, desc = null;
                    int p = sel.indexOf('(');
                    if (p >= 0) {
                        name = sel.substring(0, p);
                        desc = sel.substring(p);
                    }
                    if (name.startsWith("L") && name.contains(";")) name = name.substring(name.indexOf(';') + 1);   // 帶類別的選擇器
                    String inNew = resolveDeclared(newJ, cacheN, t, name, desc), inOld = resolveDeclared(oldJ, cacheO, t, name, desc);
                    if (inNew == null && inOld != null) {
                        problems.add("METHOD " + me + "." + memberName + " @" + simple + " selector '" + sel + "' gone from " + t);
                    } else if (inNew != null) {
                        touched.add(t + "#" + (desc == null ? name : name + desc));
                        // 只寫名稱的選擇器：名稱還在但參數列變了（@Inject 寫了目標參數的處理方法會 Invalid descriptor；
                        // 第一個參數就是 CallbackInfo 的 @Inject 沒寫目標參數，不受影響）
                        boolean ciFirst = simple.equals("Inject") && memberDesc.startsWith("(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo");
                        if (desc == null && !ciFirst) {
                            Set<String> o = descriptors(oldJ, cacheO, t, name), n = descriptors(newJ, cacheN, t, name);
                            if (!o.isEmpty() && !o.equals(n)) problems.add("DESC   " + me + "." + memberName + " @" + simple + " '" + name + "' in " + t + ": old " + o + " new " + n);
                        }
                    }
                }
                for (String[] at : ats) {
                    String tgt = at[1];
                    if (tgt == null || !tgt.startsWith("L" + PFX)) continue;
                    // Lowner;name(desc)ret 或 Lowner;field:Ldesc;
                    int semi = tgt.indexOf(';');
                    String owner = tgt.substring(1, semi), rest = tgt.substring(semi + 1);
                    boolean isField = rest.contains(":");
                    String n, d;
                    if (isField) {
                        n = rest.substring(0, rest.indexOf(':'));
                        d = rest.substring(rest.indexOf(':') + 1);
                    } else {
                        int pp = rest.indexOf('(');
                        n = pp < 0 ? rest : rest.substring(0, pp);
                        d = pp < 0 ? null : rest.substring(pp);
                    }
                    String inNew = resolve(newJ, cacheN, owner, n, d, isField), inOld = resolve(oldJ, cacheO, owner, n, d, isField);
                    if (inNew == null) problems.add("AT     " + me + "." + memberName + " @At(" + at[0] + ") target " + tgt + (inOld != null ? " (was in old)" : " (not in old either)"));
                }
            }
        }
    }

    static List<Annotation> annos(AttributedElement e) {
        List<Annotation> l = new ArrayList<>();
        e.findAttribute(Attributes.runtimeInvisibleAnnotations()).ifPresent(x -> l.addAll(x.annotations()));
        e.findAttribute(Attributes.runtimeVisibleAnnotations()).ifPresent(x -> l.addAll(x.annotations()));
        return l;
    }

    static String resolveDeclared(Map<String, byte[]> jar, Map<String, ClassModel> cache, String owner, String name, String desc) {
        ClassModel cm = model(jar, cache, owner);
        if (cm == null) return null;
        for (MethodModel mm : cm.methods()) if (mm.methodName().equalsString(name) && (desc == null || mm.methodType().equalsString(desc))) return owner;
        return null;
    }

    static void collectStrings(AnnotationValue v, List<String> out) {
        if (v instanceof AnnotationValue.OfString s) out.add(s.stringValue());
        else if (v instanceof AnnotationValue.OfArray arr) for (AnnotationValue x : arr.values()) collectStrings(x, out);
    }

    static void collectAts(AnnotationValue v, List<String[]> out) {
        if (v instanceof AnnotationValue.OfArray arr) {
            for (AnnotationValue x : arr.values()) collectAts(x, out);
            return;
        }
        if (v instanceof AnnotationValue.OfAnnotation oa) {
            String value = null, target = null;
            for (AnnotationElement el : oa.annotation().elements()) {
                if (el.name().equalsString("value") && el.value() instanceof AnnotationValue.OfString s) value = s.stringValue();
                if (el.name().equalsString("target") && el.value() instanceof AnnotationValue.OfString s) target = s.stringValue();
            }
            out.add(new String[] {value, target});
        }
    }
}
