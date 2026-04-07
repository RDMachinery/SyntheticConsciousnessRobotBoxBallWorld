# Robot Consciousness Explorer

A Java implementation of **Igor Aleksander's Five Axioms of Synthetic Consciousness**, demonstrated through a goal-directed robot that perceives a world of coloured boxes and a ball, reasons about its goals, and responds to natural language commands.

---

## Overview

This project is an educational demonstration of a genuine theoretical framework for machine consciousness. It is not a rule-based system. The robot's behaviour emerges from five interacting cognitive mechanisms — presence, attention, imagination, planning, and emotion — working together as an integrated architecture.

The project consists of two programs:

| File | Description |
|------|-------------|
| `RobotConsciousness.java` | Goal-directed robot with ball and coloured boxes, accepts natural language commands |
| `ConsciousnessExplorer.java` | Geometric shape world demonstrating raw attention and salience mechanisms |

---

## Background

**Igor Aleksander** (1937–2019) was Professor of Neural Systems Engineering at Imperial College London. Over a career spanning five decades he developed a theoretical account of what a machine would need in order to be genuinely conscious — not merely intelligent in a narrow task-solving sense, but aware of itself and its world in a meaningful way.

His answer was five axioms, described in books including *Impossible Minds* (1996) and *My Neurons, My Consciousness* (2010). The axioms were not purely philosophical — they were grounded in his practical work on RAM-based neural architectures, particularly the **Magnus** system, which exhibited learned selective attention, internal world modelling, and goal-directed behaviour.

This project implements those axioms as a running Java system in which the interplay between all five can be directly observed.

---

## The Five Axioms

### Axiom 1 — Presence
The system maintains a continuous internal representation of its world. Every tick of the simulation the positions and states of the robot, ball, and all boxes are encoded into a neural state vector. The system does not merely react to discrete events — it holds a living model of its current situation at all times.

### Axiom 2 — Attention
Not all perceptions are equally important. The system computes a dynamic salience score for every object in the scene. Salience is modulated by the current goal and by emotional state — goal-relevant objects receive boosted attention, irrelevant objects fade into the background. This mirrors Aleksander's insight that conscious attention is not a fixed priority list but a continuously recomputed focus shaped by motivation.

### Axiom 3 — Imagination
Before acting, the system simulates candidate plans internally. It evaluates imagined futures against values learned from past experience, selecting the plan estimated most likely to achieve the goal. The imagination log displays this reasoning in real time: which plans were considered, how they were scored, and which was selected.

### Axiom 4 — Planning
The imagined plan is converted into a concrete action sequence and executed step by step. The plan adapts to circumstances — if the ball is already inside a box when a delivery command is issued, the robot recognises it must first retrieve the ball, and inserts the necessary steps automatically.

### Axiom 5 — Emotion
The system maintains an affective valence — a scalar mood that shifts based on outcomes. Successful goal completion produces positive reward; stalled progress produces mild negative drift. Crucially, this emotional state feeds back into attention and imagination. A system in a positive mood attends more broadly; one that has been failing narrows its focus. Successful strategies accumulate positive value in memory and are preferred in future planning cycles.

---

## Requirements

- Java 17 or later (uses switch expressions with arrow syntax)
- No external dependencies — standard JDK only

---

## Building and Running

### RobotConsciousness

```bash
javac RobotConsciousness.java
java RobotConsciousness
```

### ConsciousnessExplorer

```bash
javac ConsciousnessExplorer.java
java ConsciousnessExplorer
```

---

## Using RobotConsciousness

Type natural language commands into the command bar at the bottom of the window. The command parser identifies colour names and action verbs to determine source and destination.

### Supported command patterns

| Command | Effect |
|---------|--------|
| `put ball in blue box` | Picks up ball from floor and places it in blue box |
| `place ball in red box` | As above, for red box |
| `move ball from blue to yellow` | Transfers ball from blue box to yellow box |
| `take ball out of red box and put it in blue box` | As above, explicit source and destination |
| `take ball out of blue box` | Removes ball from blue box and places it on the floor |
| `remove ball from yellow box` | As above, for yellow box |

Commands are processed one at a time. If the robot is mid-task, new commands are queued until it is idle.

---

## Interface Layout

```
┌─────────────────────────────────────────────────────────────┐
│  ROBOT CONSCIOUSNESS EXPLORER                               │
├──────────────────────────────────────┬──────────────────────┤
│                                      │  PHASE / MOOD        │
│                                      ├──────────────────────┤
│         SCENE                        │  AXIOM STATES        │
│   robot · ball · three boxes         ├──────────────────────┤
│                                      │  ATTENTION SALIENCE  │
│                                      ├──────────────────────┤
│                                      │  CONSCIOUSNESS LOG   │
├──────────────────────────────────────┴──────────────────────┤
│  COMMAND:  [_______________________________]  [ SEND ]      │
│  Try: "put ball in blue box"                                 │
├─────────────────────────────────────────────────────────────┤
│  EVENT LOG                                                   │
└─────────────────────────────────────────────────────────────┘
```

**Scene panel** — the robot walks across the floor, picks up the ball, carries it visibly, and places it in the target box. The goal box pulses with an amber halo. Non-goal objects are dimmed proportionally to their salience score.

**Axiom states** — live readout of what each axiom is currently doing: what the system perceives, what it is attending to, whether it is simulating, what phase of the plan it is executing, and the current emotional valence.

**Attention salience** — bar chart showing the computed salience score for every object (robot, ball, blue box, red box, yellow box, goal). Updates every tick.

**Consciousness log** — the internal reasoning trace. Shows imagination evaluations, plan selections, attention shifts, and emotional updates as they happen.

**Event log** — the action trace. Shows what the robot physically did and when.

---

## Architecture

### Class Structure

```
RobotConsciousness.java
│
├── BoxColor (enum)              RED | BLUE | YELLOW
├── Box                          World object: coloured container
├── Ball                         World object: the manipulated item
├── RobotAgent                   Physical robot: position, motion, hold state
│
├── WorldPercept                 16-dimensional sensor vector (Axiom 1)
├── RobotConsciousnessEngine     The five axioms as an integrated system
│   ├── perceive()               Axiom 1 — encode world state
│   ├── attend()                 Axiom 2 — compute object salience
│   ├── imagine()                Axiom 3 — evaluate candidate plans
│   ├── plan()                   Axiom 4 — commit to action sequence
│   └── emote()                  Axiom 5 — update mood from outcome
│
├── CommandParser                Natural language → ParseResult
├── ParseResult                  Source box, target box, description
├── TaskCoordinator              Bridges commands to robot motion phases
│
├── ScenePanel                   Swing rendering of the world
├── AxiomPanel                   Live axiom state display
├── SalienceBar                  Attention salience bar chart
├── LogArea                      Scrolling log component
└── RobotConsciousness           JFrame — main window and timer loop
```

### The Sensor Vector (Axiom 1)

The 16-dimensional percept vector encodes the full world state normalised to the range `[-1, 1]`:

```
[0]  robot x
[1]  robot y
[2]  ball x
[3]  ball y
[4]  ball containedBy box (-1 = floor, +1 = in a box)
[5]  blue box x
[6]  blue box y
[7]  blue box hasBall
[8]  red box x
[9]  red box y
[10] red box hasBall
[11] yellow box x
[12] yellow box y
[13] yellow box hasBall
[14] robot holdingBall
[15] goal box index (normalised)
```

### Salience Computation (Axiom 2)

Salience for each object is computed as the magnitude of its normalised position vector, with goal-relevant boosts applied:

```
salience(ball)     += 0.4  when goal is active
salience(goalBox)  += 0.6  always when goal is active
salience(goalAxiom) = 1.0  when goal is set

All scores *= (1.0 + mood × 0.3)   // emotional modulation
```

### Plan Evaluation (Axiom 3)

Two candidate plans are evaluated on each planning call:

- **Plan A** — deliver ball to goal box (pick up if necessary, then deposit)
- **Plan B** — wait (baseline)

Each plan is scored using:

```
score = 1.0 - (distancePenalty / planLength) + memoryBonus
```

where `memoryBonus` accumulates from past successful executions of the same plan hash.

---

## Relationship to Aleksander's Magnus Architecture

The Magnus architecture used RAM-based neurons — lookup-table neurons whose complete input/output behaviour is explicitly stored and therefore fully inspectable. This gives Magnus-style systems properties that conventional weighted neural networks lack:

- **Determinism** — identical inputs always produce identical outputs
- **Transparency** — the state of any neuron can be directly read out
- **Formal analysability** — the finite, discrete state space is amenable to exhaustive analysis

This implementation does not use RAM neurons — it uses a hash-map-based neural state memory as a simplified analogue. A production implementation faithful to Aleksander's architecture would replace the `stateMemory` map with a true RAM neuron network, bringing the determinism and transparency properties with it.

The five-axiom structure and their interactions are, however, implemented faithfully.

---

## Extending the Project

The codebase is structured to make extension straightforward.

**Add more objects** — extend the world model with additional `Box` instances or new object types. The sensor vector in `WorldPercept` will need corresponding additional dimensions.

**Richer commands** — extend `CommandParser` to handle additional verbs, negations, or conditional instructions.

**RAM neuron implementation** — replace the `stateMemory` HashMap in `RobotConsciousnessEngine` with a proper RAM neuron array. Each neuron's lookup table would be indexed by discretised input patterns, storing binary outputs trained by reinforcement.

**Multi-step planning** — the current imagination module evaluates two candidate plans. Extending it to a tree search over a richer action space would demonstrate more sophisticated goal-directed behaviour.

**Richer emotion** — replace the scalar mood with a multi-dimensional affective state (valence, arousal, dominance) and explore how different emotional profiles affect attention and planning.

---

## Further Reading

- Aleksander, I. (1996). *Impossible Minds: My Neurons, My Consciousness*. Imperial College Press.
- Aleksander, I. (2010). *My Neurons, My Consciousness*. Imperial College Press.
- Aleksander, I. & Morton, H. (1993). *Neurons and Symbols: The Stuff That Mind Is Made Of*. Chapman & Hall.
- Aleksander, I. (2000). *How to Build a Mind*. Weidenfeld & Nicolson.
- Holland, O. (Ed.) (2003). *Machine Consciousness*. Imprint Academic.
- Shanahan, M. (2010). *Embodiment and the Inner Life*. Oxford University Press.

---

## Licence

MIT Licence. See `LICENSE` for details.

---

## Acknowledgement

This project is dedicated to the memory of **Igor Aleksander** (1937–2019), whose insistence that consciousness could be studied rigorously, built experimentally, and understood theoretically remains an example worth following.
