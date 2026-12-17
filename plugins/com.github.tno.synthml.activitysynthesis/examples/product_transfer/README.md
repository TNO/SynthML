# Product transfer example

This activity synthesis example is presented in [[1]](#ref1) and models the transfer of a product from an upstream processing station (`StationA`) to a downstream station (`StationB`) using a robot.
The robot can occupy ten different positions and performs movements and product exchanges. 
Both stations have several state variables describing their operational status, such as whether they contain a product, are ready for processing, or have their doors open.
The goal is to synthesize a UML activity that transfers a product from Station A to Station B, verifies its alignment, and corrects it if necessary. 
The synthesized activity must satisfy all specified requirements, be deadlock-free, and exploit concurrency wherever possible.
The example includes atomic and non-atomic actions, as well as a non-deterministic measurement action whose outcome determines whether the product is correctly aligned.

## Opening the example in SynthML

To open the robot movement example in SynthML:
1. Create a new UML project in SynthML, via _File_ -> _New_ -> _UML Project_.
2. Open the SynthML viewpoint: right-click on the newly created UML project, click _Viewpoints Selection_, enable the _A_SynthML_ checkbox, and click _OK_.
3. Copy and paste the `model.uml` and `representations.aird` files that are in this directory, to the newly created UML project, replacing the original two files in the UML project.

In the _Outline_ view, you should now be able to see the contents of the UML model by clicking on the small arrow left of the `model.uml` file.
Inside `<Model> Model`, you can double-click on `Model Class Diagram` to see a diagram of the UML class containing the variables, requirements, specification of the to-be-synthesized activity, etc., of the example.

<img src="class_diagram.svg">

The model defines the robot's position using the `Robot_position` variable, whose type is an enumeration containing ten positions (`ROBOTPOS01`, `ROBOTPOS02`, etc.).
Additional Boolean variables describe the state of the robot and stations, including whether they contain a product, are processing, or have their doors open.
The alignment of the product in Station B is represented by the `StationB_product_aligned` variable, which can take three values: `Yes`, `No`, and `Unknown`.

In the _Outline_ view,  inside `<Class> Machine`, you can explore the actions defined for the system.
These include robot movements, product pickup and placement, station operations, and product alignment verification.
The example contains 12 robot actions, 8 station actions, and one recovery action `Robot_recenter_product`.
Each action is modeled as a UML opaque behavior, whose guards and effects can be inspected in the _SynthML_ tab of the _Properties_ view.
Some actions are non-atomic (e.g., `Robot_move_01`), meaning that other actions may execute concurrently while they are in progress.
Furthermore, the product alignment measurement `StationB_measure_product` is non-deterministic: its outcome indicates whether the product is correctly aligned (`StationB_product_aligned := Yes` or `StationB_product_aligned := No`), and the synthesized controller must handle both possible outcomes.
Apart from the actions, the model contains six requirements expressing functional and safety constraints.
For example, Station A must contain a product when processing, can be found within the `<<Requirement>> <Constraint> StationA_is_processing_requires_product`.
The to-be-synthesized activity is specified using preconditions and postconditions, without manually defining its nodes and control flows.

The preconditions specify that:

- Station A contains a clamped product that is being processed but is not correctly positioned.
- The robot does not contain a product and is positioned at either ROBOTPOS10 or ROBOTPOS07.
- Station B is empty and ready, with its door closed and product alignment unknown.

The postconditions specify that:

- Station A and the robot no longer contain a product.
- The robot is positioned at ROBOTPOS07.
- Station B contains a correctly aligned product, with its door closed and the station ready.

The exact precondition and postcondition expressions can be inspected in the _SynthML_ properties of the corresponding UML constraints.

## Synthesis of the example system

To synthesize a concrete activity for `<Activity> Main` that satisfies its pre- and postconditions as well as all requirements:
1. Right click on the `model.uml` file, and click _Perform synthesis_.
2. After a few seconds, activity synthesis will terminate. The synthesis algorithm might give a warning that some non-atomic actions are not fully reduced, namely the activity contains two separate actions for the start and end of a single behavior. This is expected, as the actions' interleaving prevent a perfect reduction.
3. The synthesized activity algorithm will have created the `output/1-Main` directory. In that directory, open the bottom-most UML file in that directory.
4. In that UML file, navigate to the `<Activity> Main` activity, right-click on it, click _New Representation_, and click _Main Activity Diagram_ to get a diagram representation of the synthesized activity.

## References

<a id="ref1"></a>
[1] Wytse Oortwijn, Andrea Peruffo, Dennis Hendriks, Jos Hegge, and Dennis Arets, "SynthML: Formalization of Synthesis of UML Activities", _submitted to_ Journal of Discrete Event Dynamic Systems (JDEDS), 2027.
