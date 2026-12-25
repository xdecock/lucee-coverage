package lucee.transformer.bytecode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lucee.transformer.bytecode.statement.tag.Tag;
import lucee.transformer.expression.Expression;

/**
 * A parse tree of the shape the engines before 7.0.0.296 give, built by hand: the classes have the simple names, the (private) field names and the
 * public getters LegacyTree reads in the engine's classes, and nothing else. They are what the unit tests of LegacyTree walk.
 */
public final class Fakes {

    private Fakes() {
    }

    public static final class Position {
        private final int line;
        private final int column;
        private final int pos;

        public Position(int line, int column, int pos) {
            this.line = line;
            this.column = column;
            this.pos = pos;
        }
    }

    public static Position at(int line, int pos) {
        return new Position(line, 1, pos);
    }

    /** a statement with a start and an end */
    public static class Node implements Statement {
        private final Position start;
        private final Position end;

        Node(Position start) {
            this.start = start;
            this.end = start == null ? null : new Position(start.line, start.column + 1, start.pos + 1);
        }

        @Override
        public Position getStart() {
            return start;
        }

        @Override
        public Position getEnd() {
            return end;
        }
    }

    public static final class BodyImpl extends Node implements Body {
        private final List<Statement> statements = new ArrayList<>();

        public BodyImpl(Statement... statements) {
            super(null);
            this.statements.addAll(Arrays.asList(statements));
        }

        @Override
        public List<Statement> getStatements() {
            return statements;
        }
    }

    public static final class Page {
        private final Object _comp;
        private final List<Statement> statements;

        public Page(boolean component, Statement... statements) {
            this._comp = component ? new Object() : null;
            this.statements = Arrays.asList(statements);
        }

        public List<Statement> getStatements() {
            return statements;
        }
    }

    /** a literal string: an expression with a start */
    public static final class LitStringImpl implements Expression {
        private final String str;
        private final Position start;

        public LitStringImpl(String str, Position start) {
            this.str = str;
            this.start = start;
        }

        @Override
        public Position getStart() {
            return start;
        }

        @Override
        public Position getEnd() {
            return start;
        }
    }

    /** an expression the tree does not name: it has a position and nothing else */
    public static final class OpOther implements Expression {
        private final Position start;

        public OpOther(Position start) {
            this.start = start;
        }

        @Override
        public Position getStart() {
            return start;
        }

        @Override
        public Position getEnd() {
            return start;
        }
    }

    /** an operand with a start and an end: a literal or a variable */
    public static class Operand implements Expression {
        private final Position start;
        private final Position end;

        public Operand(Position start, int width) {
            this.start = start;
            this.end = new Position(start.line, start.column + width, start.pos + width);
        }

        @Override
        public Position getStart() {
            return start;
        }

        @Override
        public Position getEnd() {
            return end;
        }
    }

    public static final class LitBooleanImpl extends Operand {
        private final boolean b;

        public LitBooleanImpl(boolean b, Position start) {
            super(start, 4);
            this.b = b;
        }
    }

    public static final class LitNumberImpl extends Operand {
        public LitNumberImpl(Position start) {
            super(start, 1);
        }
    }

    public static final class Null extends Operand {
        public Null(Position start) {
            super(start, 4);
        }
    }

    /** a & b, a | b ...: the operation is 0 AND, 1 OR, 2 XOR, 3 EQV, 4 IMP */
    public static final class OpBool extends Operand {
        private final int operation;
        private final Object left;
        private final Object right;

        public OpBool(int operation, Object left, Object right, Position start) {
            super(start, 10);
            this.operation = operation;
            this.left = left;
            this.right = right;
        }
    }

    public static final class OpDecision extends Operand {
        private final int op;
        private final Object left;
        private final Object right;

        public OpDecision(int op, Object left, Object right, Position start) {
            super(start, 6);
            this.op = op;
            this.left = left;
            this.right = right;
        }
    }

    public static final class OpElvis extends Operand {
        private final Object left;
        private final Object right;

        public OpElvis(Object left, Object right, Position start) {
            super(start, 6);
            this.left = left;
            this.right = right;
        }
    }

    /** the ternary, with the engine's spelling */
    public static final class OpContional extends Operand {
        private final Object cont;
        private final Object left;
        private final Object right;

        public OpContional(Object cont, Object left, Object right, Position start) {
            super(start, 12);
            this.cont = cont;
            this.left = left;
            this.right = right;
        }
    }

    public static final class OpNegate extends Operand {
        private final Object expr;

        public OpNegate(Object expr, Position start) {
            super(start, 4);
            this.expr = expr;
        }
    }

    public static final class CastBoolean extends Operand {
        private final Object expr;

        public CastBoolean(Object expr, Position start) {
            super(start, 4);
            this.expr = expr;
        }
    }

    /** a call: the member of a variable that has arguments */
    public static final class Call {
        private final Object[] arguments;

        public Call(Object... arguments) {
            this.arguments = arguments;
        }
    }

    public static final class VariableImpl extends Operand {
        private final List<Object> members;

        public VariableImpl(Position start, Object... members) {
            super(start, 3);
            this.members = Arrays.asList(members);
        }
    }

    public static final class Closure extends Node {
        private final Object name;
        private final Body body;

        public Closure(Position start, Body body) {
            super(start);
            this.name = new LitStringImpl("closure", start);
            this.body = body;
        }
    }

    public static final class ClosureAsExpression extends Operand {
        private final Closure closure;

        public ClosureAsExpression(Closure closure) {
            super(closure.getStart(), 1);
            this.closure = closure;
        }
    }

    public static final class ExpressionAsStatement extends Node {
        private final Object expr;

        public ExpressionAsStatement(Position start, Object expr) {
            super(start);
            this.expr = expr;
        }
    }

    public static final class Return extends Node {
        private final Object expr = null;

        public Return(Position start) {
            super(start);
        }
    }

    public static final class While extends Node {
        private final Object expr;
        private final Body body;

        public While(Position start, Object expr, Body body) {
            super(start);
            this.expr = expr;
            this.body = body;
        }
    }

    public static final class DoWhile extends Node {
        private final Object expr;
        private final Body body;

        public DoWhile(Object expr, Body body) {
            super(null);
            this.expr = expr;
            this.body = body;
        }
    }

    /** one branch of an if: its condition and its body */
    public static final class Pair {
        private final Object condition;
        private final Body body;

        public Pair(Object condition, Body body) {
            this.condition = condition;
            this.body = body;
        }
    }

    public static final class Condition extends Node {
        private final List<Pair> ifs = new ArrayList<>();
        private final Object _else;

        public Condition(Position start, Body otherwise, Pair... ifs) {
            super(start);
            this.ifs.addAll(Arrays.asList(ifs));
            this._else = otherwise == null ? null : new Pair(null, otherwise);
        }
    }

    public static final class Case {
        private final Object expression;
        private final Body body;
        private final Position startPos;

        public Case(Object expression, Body body, Position startPos) {
            this.expression = expression;
            this.body = body;
            this.startPos = startPos;
        }
    }

    public static final class Switch extends Node {
        private final Object expr;
        private final List<Case> cases = new ArrayList<>();
        private final Body defaultCase;

        public Switch(Position start, Body defaultCase, Case... cases) {
            super(start);
            this.expr = new OpOther(start);
            this.defaultCase = defaultCase;
            this.cases.addAll(Arrays.asList(cases));
        }
    }

    public static final class Catch {
        private final Object type;
        private final Object name;
        private final Body body;
        private final Position line;

        public Catch(String type, Body body, Position line) {
            this.type = new LitStringImpl(type, null);
            this.name = new LitStringImpl("e", null);
            this.body = body;
            this.line = line;
        }
    }

    public static final class TryCatchFinally extends Node {
        private final Body tryBody;
        private final List<Catch> catches = new ArrayList<>();
        private final Body finallyBody;

        public TryCatchFinally(Position start, Body tryBody, Body finallyBody, Catch... catches) {
            super(start);
            this.tryBody = tryBody;
            this.finallyBody = finallyBody;
            this.catches.addAll(Arrays.asList(catches));
        }
    }

    /** the tag library entry of a built-in tag */
    public static final class TagLibTag {
        private final String name;

        TagLibTag(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }
    }

    public static final class Attribute {
        private final String name;
        private final Object value;

        Attribute(String name, Object value) {
            this.name = name;
            this.value = value;
        }

        public String getName() {
            return name;
        }

        public Object getValue() {
            return value;
        }
    }

    /** any tag (and the script forms of tags): the class name is the one of the engine's tag, TagScript for the cfscript one */
    public static class TagImpl extends Node implements Tag {
        private final TagLibTag library;
        private final Map<String, Object> attributes = new LinkedHashMap<>();
        private final Body body;

        TagImpl(Position start, String name, Body body, Object... attributes) {
            super(start);
            this.library = name == null ? null : new TagLibTag(name);
            this.body = body;
            for (int i = 0; i < attributes.length; i += 2) {
                this.attributes.put((String) attributes[i], new Attribute((String) attributes[i], attributes[i + 1]));
            }
        }

        @Override
        public Object getTagLibTag() {
            return library;
        }

        @Override
        public String getFullname() {
            return library == null ? "cfcustom" : "cf" + library.name;
        }

        @Override
        public Map<String, Object> getAttributes() {
            return attributes;
        }

        @Override
        public Body getBody() {
            return body;
        }
    }

    public static TagImpl tag(Position start, String name, Body body, Object... attributes) {
        return new TagImpl(start, name, body, attributes);
    }

    /** the cfscript tag: Lucee wraps a script component in one that is not in the source */
    public static final class TagScript extends TagImpl {
        private final Object end;

        public TagScript(Position start, Position end, Body body) {
            super(start, "script", body);
            this.end = end;
        }

        @Override
        public Position getEnd() {
            return (Position) end;
        }
    }

    public static final class TagComponent extends TagImpl {
        public TagComponent(Position start, Body body) {
            super(start, "component", body);
        }
    }

    /** cfthread: the statements are in the real body */
    public static final class TagThread extends TagImpl {
        private final Body real;

        public TagThread(Position start, Body real) {
            super(start, "thread", new BodyImpl(), "action", "run");
            this.real = real;
        }

        public Body getRealBody() {
            return real;
        }
    }
}
