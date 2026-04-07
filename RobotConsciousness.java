import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.*;
import java.util.List;
import java.util.stream.*;

// ============================================================
//  WORLD MODEL
// ============================================================

enum BoxColor { BLUE, RED, YELLOW }

class Box {
    BoxColor color;
    double x, y;           // centre, normalised 0..1
    double w = 0.12, h = 0.12;
    boolean hasBall = false;

    Box(BoxColor c, double x, double y) { this.color = c; this.x = x; this.y = y; }

    boolean contains(double bx, double by) {
        return Math.abs(bx - x) < w / 2 && Math.abs(by - y) < h / 2;
    }

    Color awtColor(float alpha) {
        int a = Math.max(0, Math.min(255, (int)(alpha * 255)));
        return switch (color) {
            case BLUE   -> new Color(50,  110, 220, a);
            case RED    -> new Color(210,  55,  55, a);
            case YELLOW -> new Color(220, 190,  40, a);
        };
    }

    String name() { return color.name().charAt(0) + color.name().substring(1).toLowerCase() + " box"; }
}

class Ball {
    double x = 0.5, y = 0.75;
    double radius = 0.035;
    Box containedBy = null;   // null = on floor

    void snapToBox(Box b) {
        x = b.x; y = b.y + 0.01;
        containedBy = b;
        b.hasBall = true;
    }

    void removeFromBox() {
        if (containedBy != null) { containedBy.hasBall = false; containedBy = null; }
    }
}

class RobotAgent {
    double x = 0.1, y = 0.82;   // centre of robot body
    double targetX = x, targetY = y;
    boolean holdingBall = false;
    String statusMsg = "Idle";
    double speed = 0.008;

    // returns true when reached
    boolean moveToward(double tx, double ty) {
        double dx = tx - x, dy = ty - y;
        double dist = Math.sqrt(dx * dx + dy * dy);
        if (dist < speed) { x = tx; y = ty; return true; }
        x += dx / dist * speed;
        y += dy / dist * speed;
        return false;
    }
}

// ============================================================
//  CONSCIOUSNESS ENGINE
//  Implements Aleksander's Five Axioms contextualised for
//  a goal-directed robot in a box/ball environment.
// ============================================================

enum RobotAction { IDLE, MOVE_TO_BALL, PICK_UP_BALL, MOVE_TO_BOX, DROP_BALL, WAIT }

class WorldPercept {
    // Sensor vector fed into the neural state space
    // [robotX, robotY, ballX, ballY, ballInBox(0/1),
    //  box0X, box0Y, box0HasBall, box1X, box1Y, box1HasBall,
    //  box2X, box2Y, box2HasBall, holdingBall, goalBoxIdx(-1..1)]
    double[] vector;
    WorldPercept(double[] v) { this.vector = v.clone(); }
}

class RobotConsciousnessEngine {

    // ---- Neural state memory (Presence / Learning) ----
    private final Map<Integer, Double> stateMemory = new HashMap<>();

    // ---- Emotional valence ----
    private double mood = 0.0;

    // ---- Attention ----
    private String attendedObject = "nothing";
    private double[] salienceScores = new double[6]; // robot,ball,box0,box1,box2,goal

    // ---- Goal / Plan ----
    private Box goalBox = null;
    private boolean taskComplete = false;
    private List<RobotAction> plan = new ArrayList<>();
    private int planStep = 0;

    // ---- Imagination log ----
    private final List<String> thoughtLog = new ArrayList<>();

    // ---- Object labels for logging ----
    private static final String[] OBJ_LABELS = {"Robot","Ball","Blue box","Red box","Yellow box","Goal"};

    // ------------------------------------------------------------------
    //  AXIOM 1 — PRESENCE: encode the world into a percept vector
    // ------------------------------------------------------------------
    WorldPercept perceive(RobotAgent robot, Ball ball, List<Box> boxes) {
        double goalIdx = goalBox == null ? 0.0
                       : (boxes.indexOf(goalBox) / (double)(boxes.size()-1)) * 2 - 1;
        double[] v = {
            robot.x * 2 - 1,
            robot.y * 2 - 1,
            ball.x  * 2 - 1,
            ball.y  * 2 - 1,
            ball.containedBy != null ? 1.0 : -1.0,
            boxes.get(0).x * 2 - 1, boxes.get(0).y * 2 - 1, boxes.get(0).hasBall ? 1.0 : -1.0,
            boxes.get(1).x * 2 - 1, boxes.get(1).y * 2 - 1, boxes.get(1).hasBall ? 1.0 : -1.0,
            boxes.get(2).x * 2 - 1, boxes.get(2).y * 2 - 1, boxes.get(2).hasBall ? 1.0 : -1.0,
            robot.holdingBall ? 1.0 : -1.0,
            goalIdx
        };
        return new WorldPercept(v);
    }

    // ------------------------------------------------------------------
    //  AXIOM 2 — ATTENTION: compute salience of each world object
    //  Salience is biased toward goal-relevant objects
    // ------------------------------------------------------------------
    void attend(WorldPercept percept, RobotAgent robot, Ball ball, List<Box> boxes) {
        double[] v = percept.vector;
        // base salience = absolute magnitude of position deviation from centre
        salienceScores[0] = magnitude(v[0], v[1]);                        // robot
        salienceScores[1] = magnitude(v[2], v[3]) + (goalBox != null ? 0.4 : 0.0); // ball
        for (int i = 0; i < 3; i++) {
            salienceScores[2 + i] = magnitude(v[5 + i*3], v[6 + i*3]);
            if (goalBox != null && boxes.get(i) == goalBox)
                salienceScores[2 + i] += 0.6;  // boost goal box salience
        }
        salienceScores[5] = goalBox != null ? 1.0 : 0.0;

        // modulate by emotional state — positive mood heightens attention
        for (int i = 0; i < salienceScores.length; i++)
            salienceScores[i] *= (1.0 + mood * 0.3);

        int best = 0;
        for (int i = 1; i < salienceScores.length; i++)
            if (salienceScores[i] > salienceScores[best]) best = i;
        attendedObject = OBJ_LABELS[best];
    }

    // ------------------------------------------------------------------
    //  AXIOM 3 — IMAGINATION: simulate outcome of candidate plans
    //  Returns the plan estimated to achieve the goal
    // ------------------------------------------------------------------
    List<RobotAction> imagine(RobotAgent robot, Ball ball, List<Box> boxes) {
        if (goalBox == null) return List.of(RobotAction.IDLE);

        // Candidate plan A: pick up ball then deliver
        List<RobotAction> planA = new ArrayList<>();
        if (!robot.holdingBall) {
            if (ball.containedBy != null) planA.add(RobotAction.MOVE_TO_BOX); // go to source box
            planA.add(RobotAction.MOVE_TO_BALL);
            planA.add(RobotAction.PICK_UP_BALL);
        }
        planA.add(RobotAction.MOVE_TO_BOX);
        planA.add(RobotAction.DROP_BALL);

        // Candidate plan B: wait (do nothing — baseline)
        List<RobotAction> planB = List.of(RobotAction.WAIT);

        // Score via imagined state values
        double scoreA = estimatePlanValue(planA, robot, ball, boxes);
        double scoreB = estimatePlanValue(planB, robot, ball, boxes);

        log("IMAGINATION: Plan A (deliver) score=" + f(scoreA) +
            "  Plan B (wait) score=" + f(scoreB));
        log("IMAGINATION: Selected " + (scoreA >= scoreB ? "Plan A — will deliver ball" : "Plan B — waiting"));

        return scoreA >= scoreB ? planA : planB;
    }

    private double estimatePlanValue(List<RobotAction> p, RobotAgent robot, Ball ball, List<Box> boxes) {
        // Simple heuristic: reward shorter plans that end with DROP_BALL at goal
        if (p.contains(RobotAction.DROP_BALL) && goalBox != null) {
            double distPenalty = distance(robot.x, robot.y, goalBox.x, goalBox.y) * 0.3;
            double memoryBonus = stateMemory.getOrDefault(p.hashCode(), 0.0);
            return 1.0 - distPenalty / p.size() + memoryBonus;
        }
        return 0.1;
    }

    // ------------------------------------------------------------------
    //  AXIOM 4 — PLANNING: convert imagined plan into action queue
    // ------------------------------------------------------------------
    void plan(List<RobotAction> imaginedPlan) {
        plan = new ArrayList<>(imaginedPlan);
        planStep = 0;
        log("PLANNING: " + plan.stream().map(Enum::name).collect(Collectors.joining(" → ")));
    }

    RobotAction nextAction() {
        if (plan.isEmpty() || planStep >= plan.size()) return RobotAction.IDLE;
        return plan.get(planStep);
    }

    void advancePlan() {
        planStep++;
        if (planStep >= plan.size()) {
            plan.clear();
            planStep = 0;
        }
    }

    // ------------------------------------------------------------------
    //  AXIOM 5 — EMOTION: update mood from outcome
    // ------------------------------------------------------------------
    void emote(boolean goalAchieved, boolean progressMade) {
        double reward = goalAchieved ? 1.0 : (progressMade ? 0.3 : -0.05);
        mood = Math.max(-1.0, Math.min(1.0, mood * 0.85 + reward * 0.15));
        if (goalAchieved) {
            log("EMOTION: Goal achieved! Mood=" + f(mood) + "  [positive valence]");
            taskComplete = true;
            stateMemory.merge(plan.hashCode(), 0.5, Double::sum);
        }
    }

    // ---- Setters / Getters ----
    void setGoal(Box b) {
        goalBox = b; taskComplete = false;
        plan.clear(); planStep = 0;
        log("PRESENCE: New goal set → " + (b == null ? "none" : b.name()));
    }

    Box      getGoalBox()        { return goalBox; }
    boolean  isTaskComplete()    { return taskComplete; }
    String   getAttendedObject() { return attendedObject; }
    double[] getSalienceScores() { return salienceScores; }
    double   getMood()           { return mood; }
    List<String> getThoughtLog() { return thoughtLog; }

    private void log(String msg) {
        thoughtLog.add(msg);
        if (thoughtLog.size() > 300) thoughtLog.remove(0);
    }

    private double magnitude(double a, double b) { return Math.sqrt(a*a + b*b); }
    private double distance(double x1,double y1,double x2,double y2) {
        return Math.sqrt((x2-x1)*(x2-x1)+(y2-y1)*(y2-y1));
    }
    private String f(double v) { return String.format("%.3f", v); }
}

// ============================================================
//  COMMAND PARSER
// ============================================================

class CommandParser {
    // Returns [sourceBox or null, targetBox] pair
    // result[0] = source box to take ball from (may be null = take from floor)
    // result[1] = destination box
    static ParseResult parse(String cmd, List<Box> boxes) {
        cmd = cmd.toLowerCase().trim();
        Box source = null, target = null;

        // find colour mentions in order
        List<Box> mentioned = new ArrayList<>();
        // scan left-to-right for colour keywords
        List<int[]> hits = new ArrayList<>(); // [position, boxIndex]
        for (int i = 0; i < boxes.size(); i++) {
            String col = boxes.get(i).color.name().toLowerCase();
            int pos = cmd.indexOf(col);
            if (pos >= 0) hits.add(new int[]{pos, i});
        }
        hits.sort(Comparator.comparingInt(h -> h[0]));
        for (int[] h : hits) mentioned.add(boxes.get(h[1]));

        boolean isTake  = cmd.contains("take") || cmd.contains("remove") || cmd.contains("get");
        boolean isPut   = cmd.contains("put")  || cmd.contains("place")  || cmd.contains("drop");
        boolean isMove  = cmd.contains("move") || cmd.contains("transfer");

        if (mentioned.isEmpty()) return new ParseResult(null, null, "I could not identify any box colour in that command.");

        if (isTake && !isPut && mentioned.size() >= 1) {
            // "take ball out of blue box" → take from blue, leave on floor
            source = mentioned.get(0);
            return new ParseResult(source, null, "Take ball from " + source.name() + " and place on floor.");
        }

        if (isPut && mentioned.size() >= 1 && !isTake && !isMove) {
            // "put ball in blue box"
            target = mentioned.get(0);
            return new ParseResult(null, target, "Put ball into " + target.name() + ".");
        }

        if ((isMove || (isTake && isPut)) && mentioned.size() >= 2) {
            // "take ball out of blue box and put it in red box"
            // "move ball from red to yellow"
            source = mentioned.get(0);
            target = mentioned.get(1);
            return new ParseResult(source, target, "Move ball from " + source.name() + " to " + target.name() + ".");
        }

        if (mentioned.size() == 1) {
            target = mentioned.get(0);
            return new ParseResult(null, target, "Put ball into " + target.name() + ".");
        }

        return new ParseResult(null, null, "Command not understood. Try: 'put ball in blue box'");
    }
}

class ParseResult {
    Box source, target;
    String description;
    ParseResult(Box s, Box t, String d) { source = s; target = t; description = d; }
    boolean isValid() { return source != null || target != null; }
}

// ============================================================
//  TASK COORDINATOR
//  Bridges parsed commands → consciousness engine → robot motion
// ============================================================

enum TaskPhase {
    IDLE,
    MOVE_TO_SOURCE_BOX,   // go to source box to extract ball
    TAKE_FROM_BOX,        // pick ball out of source box
    MOVE_TO_BALL,         // go to ball on floor
    PICK_UP,              // pick up ball from floor
    MOVE_TO_TARGET,       // carry ball to target box
    DROP,                 // drop ball in target box
    PLACE_ON_FLOOR,       // drop ball on floor (take-only command)
    DONE
}

class TaskCoordinator {
    private TaskPhase phase = TaskPhase.IDLE;
    private Box sourceBox  = null;
    private Box targetBox  = null;
    private RobotConsciousnessEngine consciousness;
    private List<String> eventLog = new ArrayList<>();
    private static final double REACH = 0.06;

    TaskCoordinator(RobotConsciousnessEngine ce) { this.consciousness = ce; }

    void issueCommand(ParseResult cmd, RobotAgent robot, Ball ball, List<Box> boxes) {
        if (!cmd.isValid()) { log("COMMAND REJECTED: " + cmd.description); return; }
        sourceBox = cmd.source;
        targetBox = cmd.target;
        log("COMMAND: " + cmd.description);

        // AXIOM 1 — perceive current state
        WorldPercept p = consciousness.perceive(robot, ball, boxes);
        // AXIOM 2 — attend to relevant objects
        consciousness.attend(p, robot, ball, boxes);
        // set goal in consciousness engine
        consciousness.setGoal(targetBox != null ? targetBox : null);
        // AXIOM 3+4 — imagine and plan
        List<RobotAction> plan = consciousness.imagine(robot, ball, boxes);
        consciousness.plan(plan);

        // determine starting phase
        if (sourceBox != null && ball.containedBy == sourceBox) {
            phase = TaskPhase.MOVE_TO_SOURCE_BOX;
        } else if (ball.containedBy != null && targetBox != null) {
            // ball is in some box — go get it first
            sourceBox = ball.containedBy;
            phase = TaskPhase.MOVE_TO_SOURCE_BOX;
        } else if (ball.containedBy == null && targetBox != null) {
            phase = TaskPhase.MOVE_TO_BALL;
        } else if (sourceBox != null && ball.containedBy == sourceBox) {
            phase = TaskPhase.MOVE_TO_SOURCE_BOX;
        } else if (targetBox == null && ball.containedBy != null) {
            // take out and drop on floor
            sourceBox = ball.containedBy;
            phase = TaskPhase.MOVE_TO_SOURCE_BOX;
        } else {
            phase = TaskPhase.IDLE;
            log("Nothing to do — ball already in correct location.");
        }
    }

    // Called every timer tick. Returns true when task finishes.
    boolean tick(RobotAgent robot, Ball ball, List<Box> boxes) {
        if (phase == TaskPhase.IDLE || phase == TaskPhase.DONE) return false;

        switch (phase) {

            case MOVE_TO_SOURCE_BOX: {
                if (sourceBox == null) { phase = TaskPhase.MOVE_TO_BALL; break; }
                robot.statusMsg = "Moving to " + sourceBox.name();
                boolean arrived = robot.moveToward(sourceBox.x, sourceBox.y + 0.13);
                if (arrived) { phase = TaskPhase.TAKE_FROM_BOX; log("PRESENCE: Arrived at " + sourceBox.name()); }
                break;
            }

            case TAKE_FROM_BOX: {
                if (ball.containedBy == sourceBox) {
                    ball.removeFromBox();
                    ball.x = sourceBox.x; ball.y = sourceBox.y + 0.13;
                    robot.holdingBall = true;
                    robot.statusMsg = "Took ball from " + sourceBox.name();
                    log("ACTION: Picked ball from " + sourceBox.name());
                    consciousness.emote(false, true);
                    // AXIOM 3 — re-imagine now we have the ball
                    if (targetBox != null) {
                        consciousness.setGoal(targetBox);
                        consciousness.plan(consciousness.imagine(robot, ball, boxes));
                        phase = TaskPhase.MOVE_TO_TARGET;
                    } else {
                        phase = TaskPhase.PLACE_ON_FLOOR;
                    }
                } else {
                    log("ATTENTION: Ball not in expected box — searching floor.");
                    phase = TaskPhase.MOVE_TO_BALL;
                }
                break;
            }

            case MOVE_TO_BALL: {
                robot.statusMsg = "Moving to ball";
                boolean arrived = robot.moveToward(ball.x, ball.y);
                if (arrived) { phase = TaskPhase.PICK_UP; log("PRESENCE: Reached ball"); }
                break;
            }

            case PICK_UP: {
                robot.holdingBall = true;
                ball.x = robot.x; ball.y = robot.y;
                robot.statusMsg = "Picked up ball";
                log("ACTION: Ball picked up from floor");
                consciousness.emote(false, true);
                if (targetBox != null) {
                    consciousness.setGoal(targetBox);
                    consciousness.plan(consciousness.imagine(robot, ball, boxes));
                    phase = TaskPhase.MOVE_TO_TARGET;
                } else {
                    phase = TaskPhase.DONE;
                }
                break;
            }

            case MOVE_TO_TARGET: {
                if (targetBox == null) { phase = TaskPhase.DONE; break; }
                robot.statusMsg = "Carrying ball to " + targetBox.name();
                if (robot.holdingBall) { ball.x = robot.x; ball.y = robot.y - 0.04; }
                boolean arrived = robot.moveToward(targetBox.x, targetBox.y + 0.13);
                if (arrived) { phase = TaskPhase.DROP; log("PRESENCE: Arrived at " + targetBox.name()); }
                break;
            }

            case DROP: {
                ball.snapToBox(targetBox);
                robot.holdingBall = false;
                robot.statusMsg = "Placed ball in " + targetBox.name();
                log("ACTION: Ball placed in " + targetBox.name());
                consciousness.emote(true, true);   // AXIOM 5 — goal achieved
                phase = TaskPhase.DONE;
                break;
            }

            case PLACE_ON_FLOOR: {
                // walk to centre of world and drop
                boolean arrived = robot.moveToward(0.5, 0.78);
                if (robot.holdingBall) { ball.x = robot.x; ball.y = robot.y - 0.04; }
                if (arrived) {
                    robot.holdingBall = false;
                    ball.containedBy = null;
                    ball.x = 0.5; ball.y = 0.78;
                    robot.statusMsg = "Placed ball on floor";
                    log("ACTION: Ball placed on floor");
                    consciousness.emote(true, true);
                    phase = TaskPhase.DONE;
                }
                break;
            }

            default: break;
        }

        // update consciousness every tick
        WorldPercept p = consciousness.perceive(robot, ball, boxes);
        consciousness.attend(p, robot, ball, boxes);

        return phase == TaskPhase.DONE;
    }

    TaskPhase getPhase()          { return phase; }
    List<String> getEventLog()    { return eventLog; }
    boolean isIdle()              { return phase == TaskPhase.IDLE || phase == TaskPhase.DONE; }

    private void log(String msg) {
        eventLog.add(msg);
        if (eventLog.size() > 300) eventLog.remove(0);
    }
}

// ============================================================
//  SWING RENDERING
// ============================================================

class ScenePanel extends JPanel {
    RobotAgent robot;
    Ball ball;
    List<Box> boxes;
    RobotConsciousnessEngine consciousness;
    float pulse = 0;

    private static final Color BG      = new Color(18, 20, 32);
    private static final Color FLOOR   = new Color(30, 34, 52);
    private static final Color GRID    = new Color(35, 42, 65);
    private static final Color ROBOT_C = new Color(140, 200, 255);
    private static final Color BALL_C  = new Color(240, 240, 240);

    ScenePanel(RobotAgent r, Ball b, List<Box> bx, RobotConsciousnessEngine ce) {
        robot = r; ball = b; boxes = bx; consciousness = ce;
        setBackground(BG);
        setPreferredSize(new Dimension(640, 480));
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D)g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int W = getWidth(), H = getHeight();

        // floor
        g2.setColor(FLOOR);
        g2.fillRect(0, H * 2 / 3, W, H / 3);

        // grid
        g2.setStroke(new BasicStroke(0.5f));
        g2.setColor(GRID);
        for (int x = 0; x < W; x += 40) g2.drawLine(x, 0, x, H);
        for (int y = 0; y < H; y += 40) g2.drawLine(0, y, W, y);

        // floor line
        g2.setColor(new Color(60, 70, 110));
        g2.setStroke(new BasicStroke(1.5f));
        g2.drawLine(0, H * 2 / 3, W, H * 2 / 3);

        // draw boxes
        double[] sal = consciousness.getSalienceScores();
        for (int i = 0; i < boxes.size(); i++) {
            drawBox(g2, boxes.get(i), W, H, sal.length > 2+i ? (float)sal[2+i] : 0.5f);
        }

        // draw ball
        drawBall(g2, ball, W, H);

        // draw robot
        drawRobot(g2, robot, W, H);

        // attended object label
        g2.setFont(new Font("Monospaced", Font.BOLD, 11));
        g2.setColor(new Color(255, 220, 80));
        g2.drawString("ATTENDING: " + consciousness.getAttendedObject(), 10, H - 10);
    }

    private void drawBox(Graphics2D g2, Box box, int W, int H, float salience) {
        int cx = (int)(box.x * W), cy = (int)(box.y * H);
        int bw = (int)(box.w * W), bh = (int)(box.h * H);
        int x = cx - bw/2, y = cy - bh/2;

        boolean isGoal = box == consciousness.getGoalBox();

        // goal box pulsing halo
        if (isGoal) {
            int haloR = 8 + (int)((pulse + 1f) * 0.5f * 8);
            g2.setColor(new Color(255, 220, 80, 40 + (int)((pulse + 1f) * 0.5f * 60)));
            g2.fillRoundRect(x - haloR, y - haloR, bw + haloR*2, bh + haloR*2, 16, 16);
            g2.setColor(new Color(255, 220, 80, 120 + (int)((pulse + 1f) * 0.5f * 80)));
            g2.setStroke(new BasicStroke(2.5f));
            g2.drawRoundRect(x - haloR, y - haloR, bw + haloR*2, bh + haloR*2, 16, 16);
        }

        // box fill
        float alpha = Math.max(0.35f, Math.min(1.0f, 0.45f + salience * 0.4f));
        g2.setColor(box.awtColor(alpha * 0.55f));
        g2.fillRoundRect(x, y, bw, bh, 10, 10);
        g2.setColor(box.awtColor(alpha));
        g2.setStroke(new BasicStroke(isGoal ? 2.5f : 1.5f));
        g2.drawRoundRect(x, y, bw, bh, 10, 10);

        // lid line
        g2.setColor(box.awtColor(alpha * 0.7f));
        g2.setStroke(new BasicStroke(1f));
        g2.drawLine(x + 4, y + bh/4, x + bw - 4, y + bh/4);

        // label
        g2.setFont(new Font("Monospaced", Font.BOLD, 10));
        g2.setColor(new Color(220, 225, 240));
        String lbl = box.color.name();
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(lbl, cx - fm.stringWidth(lbl)/2, cy + bh/2 + 14);

        // ball-inside indicator
        if (box.hasBall) {
            g2.setColor(new Color(240, 240, 240, 200));
            g2.fillOval(cx - 7, cy - 7, 14, 14);
            g2.setColor(new Color(180, 180, 180));
            g2.setStroke(new BasicStroke(1f));
            g2.drawOval(cx - 7, cy - 7, 14, 14);
        }
    }

    private void drawBall(Graphics2D g2, Ball ball, int W, int H) {
        if (ball.containedBy != null) return; // drawn inside box instead
        int cx = (int)(ball.x * W), cy = (int)(ball.y * H);
        int r  = (int)(ball.radius * Math.min(W, H));

        // shadow
        g2.setColor(new Color(0, 0, 0, 60));
        g2.fillOval(cx - r + 3, cy - r + 5, r*2, r*2);

        // ball
        GradientPaint gp = new GradientPaint(cx - r, cy - r, new Color(255,255,255,230),
                                              cx + r, cy + r, new Color(160,160,170,230));
        g2.setPaint(gp);
        g2.fillOval(cx - r, cy - r, r*2, r*2);
        g2.setColor(new Color(200, 200, 210));
        g2.setStroke(new BasicStroke(1f));
        g2.drawOval(cx - r, cy - r, r*2, r*2);

        // highlight
        g2.setColor(new Color(255, 255, 255, 180));
        g2.fillOval(cx - r/3, cy - r/2, r/2, r/3);
    }

    private void drawRobot(Graphics2D g2, RobotAgent robot, int W, int H) {
        int cx = (int)(robot.x * W), cy = (int)(robot.y * H);

        // body
        int bw = 28, bh = 32;
        g2.setColor(new Color(80, 110, 160, 210));
        g2.fillRoundRect(cx - bw/2, cy - bh/2, bw, bh, 8, 8);
        g2.setColor(ROBOT_C);
        g2.setStroke(new BasicStroke(1.5f));
        g2.drawRoundRect(cx - bw/2, cy - bh/2, bw, bh, 8, 8);

        // head
        g2.setColor(new Color(100, 140, 190, 220));
        g2.fillRoundRect(cx - 10, cy - bh/2 - 14, 20, 14, 6, 6);
        g2.setColor(ROBOT_C);
        g2.drawRoundRect(cx - 10, cy - bh/2 - 14, 20, 14, 6, 6);

        // eyes
        g2.setColor(robot.holdingBall ? new Color(255,200,60) : new Color(60,200,255));
        g2.fillOval(cx - 7, cy - bh/2 - 11, 5, 5);
        g2.fillOval(cx + 2, cy - bh/2 - 11, 5, 5);

        // arm holding ball
        if (robot.holdingBall) {
            g2.setColor(new Color(80, 110, 160, 200));
            g2.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawLine(cx + bw/2, cy - 4, cx + bw/2 + 10, cy - 14);
            // small ball in hand
            g2.setColor(new Color(240,240,240,200));
            g2.fillOval(cx + bw/2 + 6, cy - 20, 10, 10);
        }

        // legs
        g2.setColor(new Color(60, 90, 140, 200));
        g2.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.drawLine(cx - 7, cy + bh/2, cx - 9, cy + bh/2 + 12);
        g2.drawLine(cx + 7, cy + bh/2, cx + 9, cy + bh/2 + 12);

        // status label
        g2.setFont(new Font("Monospaced", Font.PLAIN, 10));
        g2.setColor(new Color(160, 190, 230));
        g2.drawString(robot.statusMsg, cx - 28, cy + bh/2 + 26);
    }
}

class AxiomPanel extends JPanel {
    private String[] axiomStates = new String[5];
    private Color[]  axiomColors = {
        new Color(60, 180, 255), new Color(255,220,60),
        new Color(180,100,255),  new Color(60,220,140),
        new Color(255,100,100)
    };
    private String[] axiomNames = {"PRESENCE","ATTENTION","IMAGINATION","PLANNING","EMOTION"};

    AxiomPanel() {
        setBackground(new Color(12, 15, 25));
        setPreferredSize(new Dimension(220, 140));
        Arrays.fill(axiomStates, "—");
    }

    void update(RobotConsciousnessEngine ce, TaskPhase phase) {
        axiomStates[0] = "Perceiving world";
        axiomStates[1] = "Focus: " + ce.getAttendedObject();
        axiomStates[2] = phase == TaskPhase.IDLE || phase == TaskPhase.DONE
                        ? "Idle" : "Simulating plan";
        axiomStates[3] = phase.name().replace('_',' ').toLowerCase();
        axiomStates[4] = String.format("mood=%.2f", ce.getMood());
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D)g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int y = 12;
        for (int i = 0; i < 5; i++) {
            g2.setFont(new Font("Monospaced", Font.BOLD, 10));
            g2.setColor(axiomColors[i]);
            g2.drawString("[" + (i+1) + "] " + axiomNames[i], 8, y);
            g2.setFont(new Font("Monospaced", Font.PLAIN, 10));
            g2.setColor(new Color(180, 190, 210));
            g2.drawString("    " + axiomStates[i], 8, y + 12);
            y += 28;
        }
    }
}

class SalienceBar extends JPanel {
    private double[] scores = new double[6];
    private static final String[] LABELS = {"Robot","Ball","Blue","Red","Yellow","Goal"};
    private static final Color[] COLORS  = {
        new Color(140,200,255), new Color(240,240,240),
        new Color(50,110,220),  new Color(210,55,55),
        new Color(220,190,40),  new Color(255,220,80)
    };

    SalienceBar() {
        setBackground(new Color(12,15,25));
        setPreferredSize(new Dimension(220, 110));
    }

    void update(double[] s) { scores = s.clone(); repaint(); }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D)g;
        int W = getWidth();
        double max = Arrays.stream(scores).max().orElse(1.0);
        if (max < 0.001) max = 1.0;
        for (int i = 0; i < scores.length; i++) {
            int y = 6 + i * 17;
            int bw = (int)((W - 70) * scores[i] / max);
            bw = Math.max(2, bw);
            g2.setColor(new Color(20,25,40));
            g2.fillRoundRect(60, y, W - 64, 12, 4, 4);
            Color c = COLORS[i];
            g2.setColor(new Color(c.getRed(),c.getGreen(),c.getBlue(),180));
            g2.fillRoundRect(60, y, bw, 12, 4, 4);
            g2.setFont(new Font("Monospaced", Font.PLAIN, 10));
            g2.setColor(new Color(170,180,200));
            g2.drawString(LABELS[i], 4, y + 10);
            g2.setColor(new Color(120,130,150));
            g2.drawString(String.format("%.2f", scores[i]), W - 34, y + 10);
        }
    }
}

class LogArea extends JPanel {
    private JTextArea area;
    LogArea(String title) {
        setLayout(new BorderLayout());
        setBackground(new Color(8,10,18));
        area = new JTextArea();
        area.setBackground(new Color(8,10,18));
        area.setForeground(new Color(80,185,120));
        area.setFont(new Font("Monospaced", Font.PLAIN, 11));
        area.setEditable(false);
        area.setLineWrap(true);
        JScrollPane sp = new JScrollPane(area);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.getViewport().setBackground(new Color(8,10,18));
        add(sp, BorderLayout.CENTER);
        setBorder(BorderFactory.createTitledBorder(
            BorderFactory.createLineBorder(new Color(40,55,80)),
            title, TitledBorder.LEFT, TitledBorder.TOP,
            new Font("Monospaced", Font.BOLD, 10), new Color(80,120,180)
        ));
    }
    void update(List<String> lines) {
        int n = Math.min(lines.size(), 80);
        area.setText(String.join("\n", lines.subList(lines.size()-n, lines.size())));
        area.setCaretPosition(area.getDocument().getLength());
    }
}

// ============================================================
//  MAIN FRAME
// ============================================================

public class RobotConsciousness extends JFrame {

    private final RobotAgent robot = new RobotAgent();
    private final Ball ball = new Ball();
    private final List<Box> boxes = List.of(
        new Box(BoxColor.BLUE,   0.22, 0.55),
        new Box(BoxColor.RED,    0.50, 0.55),
        new Box(BoxColor.YELLOW, 0.78, 0.55)
    );

    private final RobotConsciousnessEngine consciousness = new RobotConsciousnessEngine();
    private final TaskCoordinator coordinator = new TaskCoordinator(consciousness);

    private ScenePanel scenePanel;
    private AxiomPanel axiomPanel;
    private SalienceBar salienceBar;
    private LogArea thoughtLogArea, eventLogArea;
    private JLabel moodLabel, phaseLabel;
    private JTextField cmdField;
    private JButton sendBtn;
    private javax.swing.Timer animTimer;
    private float pulse = 0;

    public RobotConsciousness() {
        super("Robot Consciousness  —  Aleksander's Five Axioms");
        buildUI();
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        pack();
        setLocationRelativeTo(null);
        setResizable(false);
        setVisible(true);

        animTimer = new javax.swing.Timer(60, e -> tick());
        animTimer.start();
    }

    private void buildUI() {
        Color BG    = new Color(10, 12, 20);
        Color PANEL = new Color(14, 17, 28);
        Color BORD  = new Color(35, 45, 75);

        JPanel root = new JPanel(new BorderLayout(6, 6));
        root.setBackground(BG);
        root.setBorder(BorderFactory.createEmptyBorder(8,8,8,8));

        // ---- title ----
        JPanel titleBar = new JPanel(new BorderLayout());
        titleBar.setBackground(PANEL);
        titleBar.setBorder(new CompoundBorder(
            BorderFactory.createLineBorder(BORD),
            BorderFactory.createEmptyBorder(7,12,7,12)));
        JLabel h1 = new JLabel("ROBOT CONSCIOUSNESS EXPLORER");
        h1.setFont(new Font("Monospaced", Font.BOLD, 14));
        h1.setForeground(new Color(180,200,255));
        JLabel h2 = new JLabel("Igor Aleksander · Five Axioms · Goal-Directed Behaviour");
        h2.setFont(new Font("Monospaced", Font.PLAIN, 10));
        h2.setForeground(new Color(70,95,145));
        titleBar.add(h1, BorderLayout.WEST);
        titleBar.add(h2, BorderLayout.EAST);

        // ---- scene ----
        scenePanel = new ScenePanel(robot, ball, boxes, consciousness);
        scenePanel.setBorder(BorderFactory.createLineBorder(BORD));

        // ---- right sidebar ----
        JPanel sidebar = new JPanel();
        sidebar.setLayout(new BoxLayout(sidebar, BoxLayout.Y_AXIS));
        sidebar.setBackground(BG);
        sidebar.setPreferredSize(new Dimension(230, 480));

        // status strip
        JPanel statusStrip = new JPanel(new GridLayout(2,1,2,2));
        statusStrip.setBackground(PANEL);
        statusStrip.setBorder(new CompoundBorder(BorderFactory.createLineBorder(BORD),
            BorderFactory.createEmptyBorder(5,8,5,8)));
        phaseLabel = label("PHASE:  IDLE", new Color(140,160,220));
        moodLabel  = label("MOOD:   0.000", new Color(100,200,140));
        statusStrip.add(phaseLabel);
        statusStrip.add(moodLabel);

        // axiom display
        axiomPanel = new AxiomPanel();
        axiomPanel.setBorder(new CompoundBorder(BorderFactory.createLineBorder(BORD),
            BorderFactory.createEmptyBorder(2,2,2,2)));
        JLabel axiomTitle = sectionTitle("AXIOM STATES");
        JPanel axiomWrap = titled(axiomTitle, axiomPanel, PANEL, BORD);

        // salience bars
        salienceBar = new SalienceBar();
        salienceBar.setBorder(BorderFactory.createEmptyBorder(2,2,2,2));
        JLabel salTitle = sectionTitle("ATTENTION SALIENCE");
        JPanel salWrap = titled(salTitle, salienceBar, PANEL, BORD);

        // thought log
        thoughtLogArea = new LogArea("CONSCIOUSNESS LOG");
        thoughtLogArea.setPreferredSize(new Dimension(228, 160));

        sidebar.add(statusStrip);
        sidebar.add(javax.swing.Box.createVerticalStrut(4));
        sidebar.add(axiomWrap);
        sidebar.add(javax.swing.Box.createVerticalStrut(4));
        sidebar.add(salWrap);
        sidebar.add(javax.swing.Box.createVerticalStrut(4));
        sidebar.add(thoughtLogArea);

        // ---- command bar ----
        JPanel cmdBar = new JPanel(new BorderLayout(6,0));
        cmdBar.setBackground(PANEL);
        cmdBar.setBorder(new CompoundBorder(BorderFactory.createLineBorder(BORD),
            BorderFactory.createEmptyBorder(6,10,6,10)));

        JLabel cmdLbl = new JLabel("COMMAND: ");
        cmdLbl.setFont(new Font("Monospaced", Font.BOLD, 11));
        cmdLbl.setForeground(new Color(120,150,200));

        cmdField = new JTextField();
        cmdField.setBackground(new Color(18,22,38));
        cmdField.setForeground(new Color(200,210,240));
        cmdField.setCaretColor(new Color(180,200,255));
        cmdField.setFont(new Font("Monospaced", Font.PLAIN, 12));
        cmdField.setBorder(new CompoundBorder(
            BorderFactory.createLineBorder(new Color(50,65,110)),
            BorderFactory.createEmptyBorder(3,6,3,6)));
        cmdField.addActionListener(e -> sendCommand());

        sendBtn = new JButton("SEND");
        sendBtn.setFont(new Font("Monospaced", Font.BOLD, 11));
        sendBtn.setForeground(new Color(60,200,100));
        sendBtn.setBackground(new Color(18,22,38));
        sendBtn.setFocusPainted(false);
        sendBtn.setBorder(new CompoundBorder(
            BorderFactory.createLineBorder(new Color(40,140,70)),
            BorderFactory.createEmptyBorder(4,12,4,12)));
        sendBtn.addActionListener(e -> sendCommand());

        // hint label
        JLabel hint = new JLabel(
            "  Try: \"put ball in blue box\"  |  \"move ball from blue to red\"  |  \"take ball out of red box\"");
        hint.setFont(new Font("Monospaced", Font.PLAIN, 10));
        hint.setForeground(new Color(60,80,120));

        JPanel cmdInner = new JPanel(new BorderLayout(6,0));
        cmdInner.setBackground(PANEL);
        cmdInner.add(cmdLbl,   BorderLayout.WEST);
        cmdInner.add(cmdField, BorderLayout.CENTER);
        cmdInner.add(sendBtn,  BorderLayout.EAST);

        cmdBar.add(cmdInner, BorderLayout.CENTER);
        cmdBar.add(hint,     BorderLayout.SOUTH);

        // ---- event log at bottom ----
        eventLogArea = new LogArea("EVENT LOG");
        eventLogArea.setPreferredSize(new Dimension(640, 110));

        // ---- bottom strip ----
        JPanel bottom = new JPanel(new BorderLayout(4,4));
        bottom.setBackground(BG);
        bottom.add(cmdBar,       BorderLayout.NORTH);
        bottom.add(eventLogArea, BorderLayout.CENTER);

        root.add(titleBar,   BorderLayout.NORTH);
        root.add(scenePanel, BorderLayout.CENTER);
        root.add(sidebar,    BorderLayout.EAST);
        root.add(bottom,     BorderLayout.SOUTH);

        setContentPane(root);
    }

    private void tick() {
        // advance pulse
        pulse = (pulse + 0.12f) % (2f * (float)Math.PI);
        float p = (float)Math.sin(pulse);
        scenePanel.pulse = p;

        // run coordinator one step
        boolean done = coordinator.tick(robot, ball, boxes);

        // refresh UI
        phaseLabel.setText("PHASE:  " + coordinator.getPhase().name().replace('_',' '));
        moodLabel .setText(String.format("MOOD:   %.3f", consciousness.getMood()));
        axiomPanel.update(consciousness, coordinator.getPhase());
        salienceBar.update(consciousness.getSalienceScores());
        thoughtLogArea.update(consciousness.getThoughtLog());
        eventLogArea  .update(coordinator.getEventLog());

        scenePanel.repaint();
        axiomPanel.repaint();
        salienceBar.repaint();

        if (done) {
            sendBtn.setEnabled(true);
            cmdField.setEnabled(true);
        }
    }

    private void sendCommand() {
        String cmd = cmdField.getText().trim();
        if (cmd.isEmpty()) return;
        if (!coordinator.isIdle()) {
            consciousness.getThoughtLog().add("ATTENTION: Command ignored — still executing previous task.");
            return;
        }
        cmdField.setText("");
        sendBtn.setEnabled(false);
        cmdField.setEnabled(false);

        ParseResult result = CommandParser.parse(cmd, boxes);
        if (!result.isValid()) {
            consciousness.getThoughtLog().add("PARSE ERROR: " + result.description);
            sendBtn.setEnabled(true);
            cmdField.setEnabled(true);
            return;
        }

        coordinator.issueCommand(result, robot, ball, boxes);
        sendBtn.setEnabled(false);
    }

    // helpers
    private JLabel label(String t, Color c) {
        JLabel l = new JLabel(t);
        l.setFont(new Font("Monospaced", Font.BOLD, 11));
        l.setForeground(c);
        return l;
    }

    private JLabel sectionTitle(String t) {
        JLabel l = new JLabel(t);
        l.setFont(new Font("Monospaced", Font.BOLD, 10));
        l.setForeground(new Color(60,80,130));
        return l;
    }

    private JPanel titled(JLabel title, JComponent content, Color bg, Color bord) {
        JPanel p = new JPanel(new BorderLayout(2,2));
        p.setBackground(bg);
        p.setBorder(new CompoundBorder(BorderFactory.createLineBorder(bord),
            BorderFactory.createEmptyBorder(3,3,3,3)));
        p.add(title,   BorderLayout.NORTH);
        p.add(content, BorderLayout.CENTER);
        return p;
    }

    public static void main(String[] args) {
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); }
        catch (Exception ignored) {}
        SwingUtilities.invokeLater(RobotConsciousness::new);
    }
}
