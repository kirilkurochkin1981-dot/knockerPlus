package dev.rasti.knockerplus.core;

import dev.rasti.knockerplus.tasks.BuildTask;
import dev.rasti.knockerplus.tasks.CollectTask;
import dev.rasti.knockerplus.tasks.DeliverTask;
import dev.rasti.knockerplus.tasks.GatherTask;
import dev.rasti.knockerplus.tasks.NativeJobTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns Russian chat orders (including chains) into a list of tasks. Pure text, no world access. */
public final class Parser {
    public enum Special { NONE, CANCEL, STATUS, RESUME, HELP }

    public record Result(List<Task> tasks, String reply, Special special) {}

    public static final String HELP_TEXT =
            "Умею по приказу: добыть или нарубить N штук (камень, дерево, уголь, железо, медь, золото, алмазы, "
            + "редстоун, лазурит, песок, гравий, землю, семена); найти руду; порыбачить; собрать выпавшие вещи; "
            + "построить укрытие, дом или большой дом; сделать ферму; принести всё («верни вещи»). "
            + "Можно цепочкой: «добудь 30 камня и построй дом». "
            + "«Что делаешь?» — статус, «отмени план» — стоп, «продолжи работу» — возобновить.";

    private static final Pattern SPLIT_WORDS = Pattern.compile(
            "\\s*(?:[,;.!?]| а потом | и потом | потом уже | потом | а затем | и затем | затем | после этого | после чего )\\s*");
    private static final Pattern SPLIT_VERB = Pattern.compile(
            "\\s+и\\s+(?=(?:построй|добудь|добывай|собери|подбери|принеси|вернись|верни|отдай|сделай|найди|ищи|"
            + "накопай|нарубай|нарежь|набери|создай|возведи|разбей|покопай|порыбач|сходи|посади|достань|копай|"
            + "подготовь|насобирай)\\w*)");
    private static final Pattern DIGITS = Pattern.compile("(\\d+)");

    private static final Map<String, Integer> WORD_NUMBERS = Map.ofEntries(
            Map.entry("один", 1), Map.entry("одну", 1), Map.entry("одно", 1),
            Map.entry("два", 2), Map.entry("две", 2), Map.entry("пару", 2), Map.entry("пара", 2),
            Map.entry("три", 3), Map.entry("четыре", 4), Map.entry("пять", 5), Map.entry("шесть", 6),
            Map.entry("семь", 7), Map.entry("восемь", 8), Map.entry("девять", 9), Map.entry("десять", 10),
            Map.entry("пятнадцать", 15), Map.entry("двадцать", 20), Map.entry("тридцать", 30),
            Map.entry("сорок", 40), Map.entry("пятьдесят", 50), Map.entry("шестьдесят", 60),
            Map.entry("семьдесят", 70), Map.entry("восемьдесят", 80), Map.entry("девяносто", 90),
            Map.entry("сто", 100));

    private static final Result NONE = new Result(List.of(), "", Special.NONE);

    private Parser() {}

    static boolean has(String s, String... parts) {
        for (String p : parts) if (s.contains(p)) return true;
        return false;
    }

    public static Result parse(String raw) {
        if (raw == null || raw.isBlank()) return NONE;
        String s = raw.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("\\s+", " ").trim();
        String flat = s.replaceAll("[!?.,;:«»\"]", " ").replaceAll("\\s+", " ").trim();

        if (has(flat, "отмени план", "отмени поручение", "останови план", "прекрати поручение",
                "отмени задание", "отмени задачу", "хватит работать", "прекрати работу", "брось работу",
                "отмена плана")) {
            return new Result(List.of(), "", Special.CANCEL);
        }
        if (has(flat, "что делаешь", "чем занят", "какой план", "статус задач", "как продвигается",
                "сколько осталось", "что за план")) {
            return new Result(List.of(), "", Special.STATUS);
        }
        if (has(flat, "продолжи работу", "продолжай работу", "продолжи план", "продолжи задание",
                "возобнови работу")) {
            return new Result(List.of(), "", Special.RESUME);
        }
        if (has(flat, "команды работы", "список работ", "что ты умеешь по работе")) {
            return new Result(List.of(), "", Special.HELP);
        }

        List<String> clauses = new ArrayList<>();
        for (String part : SPLIT_WORDS.split(s)) {
            for (String sub : SPLIT_VERB.split(part)) {
                String c = sub.trim().replaceFirst("^(?:сначала|сперва|для начала|и|а)\\s+", "").trim();
                if (!c.isEmpty()) clauses.add(c);
            }
        }

        List<Task> tasks = new ArrayList<>();
        boolean deliverOnly = false;
        for (String c : clauses) {
            int before = tasks.size();
            parseClause(c, tasks);
            if (tasks.size() == before && isDeliverClause(c)) {
                if (!tasks.isEmpty() && !(tasks.get(tasks.size() - 1) instanceof DeliverTask)) {
                    tasks.add(new DeliverTask());
                } else if (tasks.isEmpty()) {
                    deliverOnly = true;
                }
            }
        }
        // "порыбачь и принеси рыбу" yields the same native job twice: keep one
        for (int i = tasks.size() - 1; i > 0; i--) {
            Task a = tasks.get(i), b = tasks.get(i - 1);
            if (a instanceof NativeJobTask && b instanceof NativeJobTask && a.describe().equals(b.describe())) {
                tasks.remove(i);
            }
        }
        if (tasks.isEmpty()) return NONE; // includes lone "верни вещи": AI Knocker handles it natively
        if (deliverOnly) tasks.add(0, new DeliverTask());

        // A trailing collect order means "bring it to me".
        if (tasks.get(tasks.size() - 1) instanceof CollectTask) tasks.add(new DeliverTask());

        List<String> names = new ArrayList<>();
        for (Task t : tasks) names.add(t.describe());
        String reply = tasks.size() == 1
                ? "Понял: " + names.get(0) + ". Скажи «что делаешь?» или «отмени план»."
                : "Принял план из " + tasks.size() + " этапов: " + numbered(names)
                  + ". Скажи «что делаешь?» или «отмени план».";
        return new Result(tasks, reply, Special.NONE);
    }

    private static String numbered(List<String> names) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append("; ");
            sb.append(i + 1).append(") ").append(names.get(i));
        }
        return sb.toString();
    }

    private static boolean isDeliverClause(String c) {
        return has(c, "вернись", "верни вещи", "верни предметы", "отдай мои вещи", "отдай что несешь",
                "отдай все", "отдай всё", "принеси мне это", "принеси все мне", "принеси мне все", "принеси мне");
    }

    private static boolean wantsDelivery(String c) {
        return has(c, "принеси", "достань", "натаскай", "мне нужн", "отдай");
    }

    private static void parseClause(String c, List<Task> out) {
        boolean buildVerb = has(c, "построй", "построить", "строй", "возведи", "поставь", "сделай", "создай",
                "воздвигни", "сооруди", "разбей", "посади", "засей", "вырасти");

        // 1. structures
        if (buildVerb && has(c, "ферм", "огород", "грядк", "плантаци")) {
            out.add(new BuildTask(BuildTask.StructureType.FARM, null));
            return;
        }
        if (buildVerb && has(c, "дом", "хижин", "укрыти", "убежищ", "шалаш", "избушк", "коттедж")) {
            BuildTask.StructureType type = BuildTask.StructureType.HOUSE;
            if (has(c, "маленьк", "небольш", "крошечн", "хижин", "укрыти", "убежищ", "шалаш")) {
                type = BuildTask.StructureType.HUT;
            } else if (has(c, "больш", "просторн", "огромн")) {
                type = BuildTask.StructureType.BIG;
            }
            Resource hint = null;
            if (has(c, "деревян", "из дерева", "из бревен", "из досок")) hint = Resource.LOG;
            else if (has(c, "каменн", "из камня", "из булыжник")) hint = Resource.STONE;
            else if (has(c, "земляной", "из земли")) hint = Resource.DIRT;
            out.add(new BuildTask(type, hint));
            return;
        }

        // 2. fishing (AI Knocker's own job)
        if (has(c, "порыбач", "рыбачить", "рыбалк", "налови рыб", "поймай рыб", "принеси рыб", "половим")) {
            out.add(new NativeJobTask("пошли рыбачить", 2400, "ловить рыбу"));
            if (has(c, "принеси")) out.add(new DeliverTask());
            return;
        }

        // 3. dropped items
        if (has(c, "подготовь материал", "подготовь ресурс")) {
            out.add(new CollectTask());
            return;
        }
        if (has(c, "собери", "подбери", "подними", "принеси")
                && has(c, "дроп", "предмет", "выпавш", "вещи", "ресурсы", "лут", "добычу")) {
            out.add(new CollectTask());
            if (has(c, "принеси")) out.add(new DeliverTask());
            return;
        }

        // 4. gather a named resource
        boolean gatherVerb = has(c, "добуд", "добыва", "добыч", "накопа", "копай", "нарубай", "руби", "нарежь",
                "набери", "собери", "насобирай", "принеси", "достань", "найди", "ищи", "нужн", "натаскай", "сходи за");
        if (gatherVerb) {
            Resource r = Resource.find(c);
            if (r != null) {
                out.add(new GatherTask(r, parseCount(c, 16), false));
                if (wantsDelivery(c)) out.add(new DeliverTask());
                return;
            }
        }

        // 5. generic ore hunt: AI Knocker's native mining job
        if (has(c, "руду", "руда", "руды", "покопай", "копай со мной", "пошли копать", "начни копать",
                "в шахту", "помоги копать", "давай копать", "покопаем")) {
            out.add(new NativeJobTask("ищи руду", 3600, "искать руду"));
            if (wantsDelivery(c)) out.add(new DeliverTask());
        }
    }

    static int parseCount(String c, int def) {
        boolean stacks = c.contains("стак");
        int n = -1;
        Matcher m = DIGITS.matcher(c);
        if (m.find()) {
            try { n = Integer.parseInt(m.group(1)); } catch (NumberFormatException ignored) {}
        } else {
            for (String w : c.split(" ")) {
                Integer v = WORD_NUMBERS.get(w);
                if (v != null) { n = v; break; }
            }
        }
        if (stacks) n = (n <= 0 ? 1 : n) * 64;
        if (n <= 0) n = def;
        return Math.min(n, 512);
    }
}
