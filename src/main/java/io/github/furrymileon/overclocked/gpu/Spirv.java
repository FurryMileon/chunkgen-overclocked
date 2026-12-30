package io.github.furrymileon.overclocked.gpu;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

final class Spirv {
    private static final int FUNCTION = 7;
    private static final int NAME = 5, DECORATE = 71, VARIABLE = 59, LABEL = 248;
    private final int[] input;
    private final Map<Integer, String> names = new HashMap<>();
    private final Map<String, Method> methods = new HashMap<>();
    private final Map<Integer, Method> functions = new HashMap<>();
    private final Map<Integer, Consumer<Fn>> bindings = new HashMap<>();
    private final ArrayDeque<Integer> pending = new ArrayDeque<>();
    private final BitSet reachable = new BitSet();
    private final Map<Integer, Integer> pointers = new HashMap<>(), pointees = new HashMap<>();
    private final Map<Literal, Integer> literals = new HashMap<>();
    private final Map<Integer, Replacement> replacements = new HashMap<>();
    private final Words constants = new Words(), annotations = new Words();
    private final BitSet removed = new BitSet(), types = new BitSet();
    private int[] values;
    private int next, firstType = -1, firstFunction = -1;
    private int boolType, intType, floatType, doubleType, longType, voidType, glsl;

    private record Literal(int type, long bits) {}
    private record Method(int id, int type, int[] params, int start, int body, int end) {}
    private record Replacement(int end, Words code) {}

    private static final class Words {
        int[] data = new int[64];
        int count;

        void ensure(int n) {
            if (count + n > data.length) data = Arrays.copyOf(data, Math.max(data.length * 2, count + n));
        }

        void append(int[] words, int offset, int n) {
            ensure(n);
            System.arraycopy(words, offset, data, count, n);
            count += n;
        }

        void append(Words words) {
            append(words.data, 0, words.count);
        }

        void op(int opcode, int... operands) {
            ensure(1 + operands.length);
            data[count++] = (operands.length + 1) << 16 | opcode;
            append(operands, 0, operands.length);
        }
    }

    Spirv(byte[] library) {
        if ((library.length & 3) != 0) throw new IllegalArgumentException("invalid SPIR-V length");
        input = new int[library.length / 4];
        ByteBuffer.wrap(library).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(input);
        if (input.length < 5 || input[0] != 0x07230203) throw new IllegalArgumentException("invalid SPIR-V header");
        next = input[3];
        values = new int[next + 256];
        for (int p = 5; p < input.length; p = after(p)) {
            int op = input[p] & 65535;
            int a = input[p + 1];
            if (op >= 19 && op <= 39) {
                if (firstType < 0) firstType = p;
                types.set(a);
            }
            switch (op) {
                case NAME -> {
                    int start = (p + 2) * 4, k = start;
                    while (library[k] != 0 && library[k] != '(') k++;
                    names.put(a, new String(library, start, k - start, StandardCharsets.UTF_8));
                }
                case 11 -> glsl = a;
                case 15 -> require(input[p + 2]); // OpEntryPoint
                case 19 -> voidType = a;
                case 20 -> boolType = a;
                case 21 -> {
                    if (input[p + 2] == 32 && input[p + 3] == 1) intType = a;
                    if (input[p + 2] == 64 && input[p + 3] == 0) longType = a;
                }
                case 22 -> {
                    if (input[p + 2] == 32) floatType = a;
                    if (input[p + 2] == 64) doubleType = a;
                }
                case 32 -> {
                    if (input[p + 2] == FUNCTION) {
                        int target = input[p + 3];
                        pointers.put(target, a);
                        pointees.put(a, target);
                    }
                }
                case 54 -> {
                    if (firstFunction < 0) firstFunction = p;
                    int id = input[p + 2], cursor = after(p);
                    var params = new ArrayList<Integer>();
                    while ((input[cursor] & 65535) == 55) {
                        int param = input[cursor + 2];
                        params.add(param);
                        values[param] = input[cursor + 1];
                        cursor = after(cursor);
                    }
                    int end = cursor;
                    while ((input[end] & 65535) != 56) end = after(end);
                    var method = new Method(id, a, params.stream().mapToInt(Integer::intValue).toArray(), p, cursor, end);
                    methods.put(names.get(id), method);
                    functions.put(id, method);
                    p = end;
                }
            }
        }
    }

    private int after(int p) {
        int count = input[p] >>> 16;
        if (count == 0 || count > input.length - p) throw new IllegalArgumentException("invalid SPIR-V instruction");
        return p + count;
    }

    private int id(int type) {
        if (type == 0) throw new IllegalArgumentException("shader type not available");
        if (next >= values.length) values = Arrays.copyOf(values, next * 2);
        values[next] = type;
        return next++;
    }

    private int pointer(int type) {
        return pointers.computeIfAbsent(type, key -> {
            int ptr = id(type);
            constants.op(32, ptr, FUNCTION, type);
            pointees.put(ptr, type);
            return ptr;
        });
    }

    void replace(String name, Consumer<Fn> body) {
        Method m = methods.get(name);
        if (m != null) bindings.put(m.id, body);
    }

    private void require(int id) {
        if (!reachable.get(id)) {
            reachable.set(id);
            pending.addLast(id);
        }
    }

    // glslang keeps helpers referenced only by the generated graph. Resolve that graph
    // from the entry point before emitting it, instead of shipping every graph in every stage.
    private void link() {
        while (!pending.isEmpty()) {
            int id = pending.removeFirst();
            Method method = functions.get(id);
            Consumer<Fn> body = bindings.get(id);
            if (body != null) {
                bind(method, body);
            } else {
                for (int p = method.body; p < method.end; p = after(p)) {
                    if ((input[p] & 65535) == 57) require(input[p + 3]); // OpFunctionCall
                }
            }
        }
        for (var method : functions.values()) {
            if (!reachable.get(method.id)) {
                discardIds(method.start, method.end);
                replacements.put(method.start, new Replacement(after(method.end), new Words()));
            }
        }
    }

    private void discardIds(int start, int end) {
        for (int p = start; p < end; p = after(p)) {
            int op = input[p] & 65535;
            if (op == LABEL) removed.set(input[p + 1]);
            else if (after(p) - p >= 3 && types.get(input[p + 1])) removed.set(input[p + 2]);
        }
    }

    private void bind(Method m, Consumer<Fn> body) {
        discardIds(m.body, m.end);
        Fn fn = new Fn(m);
        body.accept(fn);
        if (!fn.terminated) {
            if (m.type != voidType) throw new IllegalArgumentException("missing return in " + names.get(m.id));
            fn.code.op(253);
        }
        fn.locals.append(fn.code);
        replacements.put(m.body, new Replacement(m.end, fn.locals));
    }

    byte[] finish() {
        link();
        for (String name : new String[]{"columns","corners","blockDensity","oreFields","climateColumns","climate",
                "volumeUpper","pointUpper","probeDensity","volumeExclusion","query0","query1","query2","query3","query4",
                "query5","query6","query7","query8","query9","query10","query11","query12","material"}) {
            Method function = methods.get(name);
            if (function != null && reachable.get(function.id) && !replacements.containsKey(function.body))
                throw new IllegalArgumentException("unbound shader function " + name);
        }
        Words output = new Words();
        output.append(input, 0, 5);
        output.data[3] = next;
        for (int p = 5; p < input.length;) {
            if (p == firstType) output.append(annotations);
            if (p == firstFunction) output.append(constants);
            Replacement r = replacements.get(p);
            if (r != null) {
                output.append(r.code);
                p = r.end;
                continue;
            }
            int op = input[p] & 65535;
            if (!((op == NAME || op == DECORATE) && removed.get(input[p + 1]))) output.append(input, p, after(p) - p);
            p = after(p);
        }
        byte[] result = new byte[output.count * 4];
        ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().put(output.data, 0, output.count);
        return result;
    }

    final class Fn {
        private final Method method;
        private final Words locals = new Words(), code = new Words();
        private boolean terminated;

        Fn(Method method) {
            this.method = method;
            locals.op(LABEL, next++);
        }

        private int literal(int type, long bits) {
            return literals.computeIfAbsent(new Literal(type, bits), key -> {
                int n = id(type);
                if (type == boolType) constants.op(bits != 0 ? 41 : 42, type, n);
                else if (type == longType || type == doubleType) constants.op(43, type, n, (int) bits, (int) (bits >>> 32));
                else constants.op(43, type, n, (int) bits);
                return n;
            });
        }

        int i(int v) { return literal(intType, v); }
        int f(float v) { return literal(floatType, Float.floatToRawIntBits(v)); }
        int d(double v) { return literal(doubleType, Double.doubleToRawLongBits(v)); }
        int u64(long v) { return literal(longType, v); }
        int bool(boolean v) { return literal(boolType, v ? 1 : 0); }

        private int op(int instruction, int type, int... args) {
            int result = id(type);
            code.ensure(args.length + 3);
            code.data[code.count++] = (args.length + 3) << 16 | instruction;
            code.data[code.count++] = type;
            code.data[code.count++] = result;
            code.append(args, 0, args.length);
            if (instruction == 129 || instruction == 131 || instruction == 133 || instruction == 136)
                annotations.op(DECORATE, result, 42);
            return result;
        }

        int param(int index) {
            int p = method.params[index];
            return op(61, pointees.get(values[p]), p);
        }

        private int element(int parameter, int index) {
            return op(65, pointer(floatType), method.params[parameter], i(index));
        }

        int get(int parameter, int index) { return op(61, floatType, element(parameter, index)); }
        void put(int parameter, int index, int value) {
            if (values[value] != floatType) throw new IllegalArgumentException("expected float result");
            code.op(62, element(parameter, index), value);
        }

        int call(String name, int... args) {
            Method m = methods.get(name);
            if (m == null || args.length != m.params.length) throw new IllegalArgumentException("missing shader helper " + name);
            int[] operands = new int[args.length + 1];
            operands[0] = m.id;
            require(m.id);
            for (int k = 0; k < args.length; k++) {
                int type = values[m.params[k]];
                if (values[args[k]] != pointees.get(type)) throw new IllegalArgumentException("type of " + name + " argument " + k);
                int slot = id(type);
                locals.op(VARIABLE, type, slot, FUNCTION);
                code.op(62, slot, args[k]);
                operands[k + 1] = slot;
            }
            return op(57, m.type, operands);
        }

        private int numeric(int a, int b) {
            int type = values[a];
            if (type != values[b] || type != intType && type != floatType && type != doubleType)
                throw new IllegalArgumentException("inconsistent shader operand types");
            return type;
        }

        private int arithmetic(int op, int a, int b) {
            int type = numeric(a, b);
            return op(type == intType ? op : op + 1, type, a, b);
        }

        int add(int a, int b) { return arithmetic(128, a, b); }
        int sub(int a, int b) { return arithmetic(130, a, b); }
        int mul(int a, int b) { return arithmetic(132, a, b); }
        int div(int a, int b) { return arithmetic(135, a, b); }
        int neg(int a) { return op(values[a] == intType ? 126 : 127, values[a], a); }
        int abs(int a) { return op(12, values[a], glsl, values[a] == intType ? 5 : 4, a); }
        int min(int a, int b) { return select(lt(b, a), b, a); }
        int max(int a, int b) { return select(gt(b, a), b, a); }
        int clamp(int a, int low, int high) { return min(max(a, low), high); }
        int eq(int a, int b) { return op(numeric(a, b) == intType ? 170 : 180, boolType, a, b); }
        int ne(int a, int b) { return not(eq(a, b)); }
        int lt(int a, int b) { return op(numeric(a, b) == intType ? 177 : 184, boolType, a, b); }
        int le(int a, int b) { return op(numeric(a, b) == intType ? 179 : 188, boolType, a, b); }
        int gt(int a, int b) { return lt(b, a); }
        int ge(int a, int b) { return le(b, a); }
        int and(int a, int b) { return op(167, boolType, a, b); }
        int or(int a, int b) { return op(166, boolType, a, b); }
        int not(int a) { return op(168, boolType, a); }
        int select(int condition, int yes, int no) {
            if (values[yes] != values[no]) throw new IllegalArgumentException("shader selection type");
            return op(169, values[yes], condition, yes, no);
        }

        private int convert(int a, int to) {
            if (values[a] == to) return a;
            return op(values[a] == intType ? 111 : to == intType ? 110 : 115, to, a);
        }

        int asFloat(int a) { return convert(a, floatType); }
        int asDouble(int a) { return convert(a, doubleType); }
        int asInt(int a) { return convert(a, intType); }

        void when(int condition, Runnable then) {
            int yes = next++, merge = next++;
            code.op(247, merge, 0);
            code.op(250, condition, yes, merge);
            code.op(LABEL, yes);
            then.run();
            if (!terminated) code.op(249, merge);
            code.op(LABEL, merge);
            terminated = false;
        }

        boolean terminated() { return terminated; }
        void ret(int value) {
            if (values[value] != method.type) throw new IllegalArgumentException("shader return type");
            code.op(254, value);
            terminated = true;
        }
    }
}
