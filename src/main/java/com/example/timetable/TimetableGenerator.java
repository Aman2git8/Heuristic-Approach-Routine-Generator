package com.example.timetable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * TimetableGenerator: implements the heuristic timetable algorithm described in the paper.
 *
 * Key concepts mapped to the paper:
 * - Input data is provided by data.json (days, slots, teachers, subjects)
 * - A random draft sequence is generated proportional to required weekly lectures
 * - Rehabilitate tries to place a subject on a day, checking teacher availability and limits
 * - Clash and dayclash deques are used to reattempt placements
 */
public class TimetableGenerator {
    static class Assignment {
        final String subject;
        final String teacher;
        Assignment(String subject, String teacher) { this.subject = subject; this.teacher = teacher; }
        @Override public String toString() { return teacher + "/" + subject; }
    }

    private final List<String> days;
    private final Map<String, JSONObject> subjects; // subject name -> JSONObject config
    private final Map<String, JSONObject> teachers; // teacher name -> JSONObject config
    private final int slotsPerDay;
    private final int defaultMaxLecturesPerTeacherWeek;
    private final Map<String, Assignment[]> finalTT; // day -> array of slots (0-based)
    private final Map<String, Integer> teacherAssignedCount = new HashMap<>();
    private final Map<String, Integer> subjectRemaining = new HashMap<>();
    private final Map<String, Set<String>> subjectDailyFlag = new HashMap<>();
    private final Map<String, Map<String, Set<Integer>>> teacherAvail = new HashMap<>();
    private final Deque<String> clash = new ArrayDeque<>();
    private final Deque<String> dayclash = new ArrayDeque<>();
    private final Random rnd;

    public TimetableGenerator(JSONObject config, long randomSeed) {
        rnd = new Random(randomSeed);
        // parse days
        this.days = new ArrayList<>();
        JSONArray da = config.getJSONArray("days");
        for (int i = 0; i < da.length(); i++) days.add(da.getString(i));
        this.slotsPerDay = config.getInt("slots_per_day");
        this.defaultMaxLecturesPerTeacherWeek = config.optInt("max_lectures_per_teacher_week", 9999);
        // parse teachers
        this.teachers = new HashMap<>();
        JSONObject tjs = config.getJSONObject("teachers");
        for (String key : tjs.keySet()) {
            teachers.put(key, tjs.getJSONObject(key));
        }
        // parse subjects
        this.subjects = new HashMap<>();
        JSONObject sjs = config.getJSONObject("subjects");
        for (String key : sjs.keySet()) {
            subjects.put(key, sjs.getJSONObject(key));
            subjectRemaining.put(key, sjs.getJSONObject(key).getInt("required_per_week"));
        }
        // prepare finalTT
        finalTT = new LinkedHashMap<>();
        for (String d : days) {
            finalTT.put(d, new Assignment[slotsPerDay]);
            subjectDailyFlag.put(d, new HashSet<>());
        }
        // preprocess teacher availability into sets for quick check
        for (String t : teachers.keySet()) {
            JSONObject tcfg = teachers.get(t);
            JSONObject avail = tcfg.getJSONObject("availability");
            Map<String, Set<Integer>> dayMap = new HashMap<>();
            for (String d : days) {
                Set<Integer> set = new HashSet<>();
                if (avail.has(d)) {
                    JSONArray arr = avail.getJSONArray(d);
                    for (int i = 0; i < arr.length(); i++) set.add(arr.getInt(i));
                }
                dayMap.put(d, set);
            }
            teacherAvail.put(t, dayMap);
            teacherAssignedCount.put(t, 0);
        }
    }

    // Build a flattened and shuffled subject sequence based on remaining requirements
    private List<String> generateRandomSubjectSequence() {
        List<String> seq = new ArrayList<>();
        for (String s : subjectRemaining.keySet()) {
            int rem = subjectRemaining.getOrDefault(s, 0);
            for (int i = 0; i < rem; i++) seq.add(s);
        }
        Collections.shuffle(seq, rnd);
        // avoid adjacent duplicates where possible (light pass)
        for (int i = 1; i < seq.size(); i++) {
            if (seq.get(i).equals(seq.get(i-1))) {
                for (int j = i+1; j < seq.size(); j++) {
                    if (!seq.get(j).equals(seq.get(i))) {
                        Collections.swap(seq, i, j);
                        break;
                    }
                }
            }
        }
        return seq;
    }

    // check teacher availability for a slot (slotNo is 1-based)
    private boolean teacherIsAvailable(String teacher, String day, int slotNo) {
        Map<String, Set<Integer>> dayMap = teacherAvail.getOrDefault(teacher, Collections.emptyMap());
        return dayMap.getOrDefault(day, Collections.emptySet()).contains(slotNo);
    }

    // rehabilitate: try to place subject on 'day' into any free slot considering constraints
    private boolean rehabilitate(String subject, String day) {
        // determine teacher candidates: preferred first
        List<String> candidates = new ArrayList<>();
        JSONObject sCfg = subjects.get(subject);
        if (sCfg.has("preferred_teachers")) {
            JSONArray pref = sCfg.getJSONArray("preferred_teachers");
            for (int i = 0; i < pref.length(); i++) {
                String t = pref.getString(i);
                if (teachers.containsKey(t)) candidates.add(t);
            }
        }
        // fallback: any teacher who can teach subject
        if (candidates.isEmpty()) {
            for (String t : teachers.keySet()) {
                JSONArray subjList = teachers.get(t).getJSONArray("subjects");
                for (int i = 0; i < subjList.length(); i++) {
                    if (subjList.getString(i).equals(subject)) {
                        candidates.add(t);
                        break;
                    }
                }
            }
        }

        // if subject already scheduled today, cannot place (paper constraint)
        if (subjectDailyFlag.getOrDefault(day, Collections.emptySet()).contains(subject)) return false;

        // try slots (0-based index, but slotNo is 1-based)
        for (int si = 0; si < slotsPerDay; si++) {
            if (finalTT.get(day)[si] != null) continue;
            int slotNo = si + 1;
            for (String t : candidates) {
                if (!teacherIsAvailable(t, day, slotNo)) continue;
                int assigned = teacherAssignedCount.getOrDefault(t, 0);
                int limit = teachers.get(t).optInt("max_week", defaultMaxLecturesPerTeacherWeek);
                if (assigned >= limit) continue;
                // OK assign
                finalTT.get(day)[si] = new Assignment(subject, t);
                teacherAssignedCount.put(t, assigned+1);
                subjectRemaining.put(subject, Math.max(0, subjectRemaining.get(subject)-1));
                subjectDailyFlag.get(day).add(subject);
                return true;
            }
        }
        return false; // no slot found today
    }

    public void generate() {
        // iterate days
        for (String day : days) {
            // clear daily flag for this day (already initialized)
            subjectDailyFlag.put(day, new HashSet<>());

            // first try dayclash items from previous day
            Deque<String> nextDayclash = new ArrayDeque<>();
            while (!dayclash.isEmpty()) {
                String s = dayclash.poll();
                boolean ok = rehabilitate(s, day);
                if (!ok) nextDayclash.add(s);
            }
            dayclash.addAll(nextDayclash); // carry leftovers forward

            // generate random sequence of remaining subjects
            List<String> seq = generateRandomSubjectSequence();
            for (String subject : new ArrayList<>(seq)) {
                if (subjectRemaining.getOrDefault(subject, 0) <= 0) continue;
                boolean ok = rehabilitate(subject, day);
                if (!ok) clash.add(subject);
            }

            // try to resolve clashes; if still not possible move to dayclash
            Deque<String> leftoverClash = new ArrayDeque<>();
            while (!clash.isEmpty()) {
                String s = clash.poll();
                boolean ok = rehabilitate(s, day);
                if (!ok) leftoverClash.add(s);
            }
            dayclash.addAll(leftoverClash);
        }

        // one final pass try to place any remaining sessions
        for (String subject : new ArrayList<>(subjectRemaining.keySet())) {
            int rem = subjectRemaining.getOrDefault(subject, 0);
            for (int i = 0; i < rem; i++) {
                boolean placed = false;
                for (String d : days) {
                    if (subjectDailyFlag.getOrDefault(d, Collections.emptySet()).contains(subject)) continue;
                    if (rehabilitate(subject, d)) { placed = true; break; }
                }
                if (!placed) break;
            }
        }
    }

    public void printTimetable() {
        // header
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%-6s", "Slot"));
        for (String d : days) sb.append(String.format("\t%-15s", d));
        sb.append("\n");

        for (int si = 0; si < slotsPerDay; si++) {
            sb.append(String.format("%-6s", "TS" + (si+1)));
            for (String d : days) {
                Assignment a = finalTT.get(d)[si];
                String cell = (a == null) ? "FREE" : a.toString();
                sb.append(String.format("\t%-15s", cell));
            }
            sb.append("\n");
        }
        System.out.println(sb.toString());
    }

    public void reportUnplaced() {
        boolean any = false;
        System.out.println();
        for (String s : subjectRemaining.keySet()) {
            int rem = subjectRemaining.getOrDefault(s, 0);
            if (rem > 0) {
                if (!any) {
                    System.out.println("Unplaced sessions (could not be scheduled under constraints):");
                    any = true;
                }
                System.out.println("  " + s + ": " + rem + " lecture(s) remaining");
            }
        }
        if (!any) {
            System.out.println("All subjects scheduled as per requested weekly counts.");
        }
    }
}
