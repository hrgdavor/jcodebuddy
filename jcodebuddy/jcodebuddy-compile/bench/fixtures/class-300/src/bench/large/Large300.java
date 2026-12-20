// @generated-style bench fixture: a deliberately ordinary ~300-line class.
// Regenerate with the pattern below; the point is size, not shape.
package bench.large;

import java.util.ArrayList;
import java.util.List;

/** About three hundred lines of ordinary code: fields, loops, string work. */
public class Large300 {
    private int alpha;
    private int beta;
    private int gamma;
    private int delta;
    private int epsilon;
    private int zeta;
    private int eta;
    private int theta;

    private final List<String> labels = new ArrayList<>();


    /** Work item 0: arithmetic over the fields, no side effects outside this class. */
    public int compute00(int seed) {
        int total = seed;
        total -= alpha * 22;
        total -= beta * 39;
        total -= gamma * 97;
        total += delta * 35;
        total -= epsilon * 15;
        total -= zeta * 75;
        total += eta * 14;
        total += theta * 39;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 28;
        }
        if (total % 7 == 0) {
            total += 168;
        }
        return total;
    }

    /** Work item 1: arithmetic over the fields, no side effects outside this class. */
    public int compute01(int seed) {
        int total = seed;
        total -= alpha * 7;
        total -= beta * 43;
        total += gamma * 51;
        total += delta * 87;
        total += epsilon * 53;
        total -= zeta * 39;
        total += eta * 27;
        total += theta * 26;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 19;
        }
        if (total % 7 == 0) {
            total += 60;
        }
        return total;
    }

    /** Work item 2: arithmetic over the fields, no side effects outside this class. */
    public int compute02(int seed) {
        int total = seed;
        total -= alpha * 59;
        total += beta * 10;
        total += gamma * 93;
        total += delta * 75;
        total += epsilon * 19;
        total += zeta * 43;
        total += eta * 55;
        total -= theta * 7;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 12;
        }
        if (total % 7 == 0) {
            total += 330;
        }
        return total;
    }

    /** Work item 3: arithmetic over the fields, no side effects outside this class. */
    public int compute03(int seed) {
        int total = seed;
        total -= alpha * 7;
        total += beta * 63;
        total -= gamma * 90;
        total += delta * 30;
        total += epsilon * 83;
        total += zeta * 58;
        total -= eta * 41;
        total += theta * 55;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 24;
        }
        if (total % 7 == 0) {
            total += 723;
        }
        return total;
    }

    /** Work item 4: arithmetic over the fields, no side effects outside this class. */
    public int compute04(int seed) {
        int total = seed;
        total -= alpha * 21;
        total += beta * 74;
        total += gamma * 50;
        total -= delta * 1;
        total -= epsilon * 25;
        total += zeta * 39;
        total -= eta * 13;
        total -= theta * 6;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 11;
        }
        if (total % 7 == 0) {
            total += 624;
        }
        return total;
    }

    /** Work item 5: arithmetic over the fields, no side effects outside this class. */
    public int compute05(int seed) {
        int total = seed;
        total += alpha * 65;
        total -= beta * 40;
        total -= gamma * 21;
        total -= delta * 53;
        total -= epsilon * 54;
        total += zeta * 58;
        total += eta * 3;
        total -= theta * 38;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 8;
        }
        if (total % 7 == 0) {
            total += 940;
        }
        return total;
    }

    /** Work item 6: arithmetic over the fields, no side effects outside this class. */
    public int compute06(int seed) {
        int total = seed;
        total += alpha * 22;
        total -= beta * 86;
        total -= gamma * 43;
        total += delta * 3;
        total += epsilon * 2;
        total += zeta * 84;
        total += eta * 38;
        total += theta * 14;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 30;
        }
        if (total % 7 == 0) {
            total += 576;
        }
        return total;
    }

    /** Work item 7: arithmetic over the fields, no side effects outside this class. */
    public int compute07(int seed) {
        int total = seed;
        total -= alpha * 89;
        total -= beta * 65;
        total += gamma * 83;
        total += delta * 81;
        total += epsilon * 39;
        total -= zeta * 63;
        total -= eta * 35;
        total += theta * 38;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 12;
        }
        if (total % 7 == 0) {
            total += 911;
        }
        return total;
    }

    /** Work item 8: arithmetic over the fields, no side effects outside this class. */
    public int compute08(int seed) {
        int total = seed;
        total += alpha * 52;
        total += beta * 26;
        total += gamma * 60;
        total += delta * 38;
        total -= epsilon * 19;
        total -= zeta * 55;
        total += eta * 59;
        total -= theta * 57;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 25;
        }
        if (total % 7 == 0) {
            total += 720;
        }
        return total;
    }

    /** Work item 9: arithmetic over the fields, no side effects outside this class. */
    public int compute09(int seed) {
        int total = seed;
        total += alpha * 4;
        total += beta * 88;
        total += gamma * 79;
        total -= delta * 82;
        total -= epsilon * 86;
        total += zeta * 6;
        total -= eta * 2;
        total += theta * 13;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 2;
        }
        if (total % 7 == 0) {
            total += 747;
        }
        return total;
    }

    /** Work item 10: arithmetic over the fields, no side effects outside this class. */
    public int compute10(int seed) {
        int total = seed;
        total -= alpha * 2;
        total -= beta * 16;
        total -= gamma * 2;
        total -= delta * 93;
        total += epsilon * 26;
        total -= zeta * 93;
        total -= eta * 64;
        total -= theta * 15;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 13;
        }
        if (total % 7 == 0) {
            total += 853;
        }
        return total;
    }

    /** Work item 11: arithmetic over the fields, no side effects outside this class. */
    public int compute11(int seed) {
        int total = seed;
        total += alpha * 79;
        total -= beta * 55;
        total -= gamma * 21;
        total -= delta * 21;
        total -= epsilon * 19;
        total -= zeta * 4;
        total -= eta * 44;
        total -= theta * 72;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 18;
        }
        if (total % 7 == 0) {
            total += 255;
        }
        return total;
    }

    /** Work item 12: arithmetic over the fields, no side effects outside this class. */
    public int compute12(int seed) {
        int total = seed;
        total -= alpha * 52;
        total -= beta * 18;
        total += gamma * 24;
        total -= delta * 78;
        total += epsilon * 63;
        total += zeta * 58;
        total += eta * 20;
        total -= theta * 50;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 18;
        }
        if (total % 7 == 0) {
            total += 59;
        }
        return total;
    }

    /** Work item 13: arithmetic over the fields, no side effects outside this class. */
    public int compute13(int seed) {
        int total = seed;
        total += alpha * 84;
        total += beta * 78;
        total -= gamma * 51;
        total += delta * 27;
        total += epsilon * 63;
        total += zeta * 78;
        total -= eta * 33;
        total += theta * 11;
        for (int index = 0; index < labels.size(); index++) {
            total += labels.get(index).length() * 11;
        }
        if (total % 7 == 0) {
            total += 933;
        }
        return total;
    }
}
