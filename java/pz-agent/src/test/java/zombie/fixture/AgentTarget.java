package zombie.fixture;

public final class AgentTarget {
    public int calls;
    public int branch;
    public String thrown;
    public static int staticCalls;

    public void render() {
        calls++;
    }

    public void render(int amount) {
        calls += amount;
    }

    public int value() {
        return calls;
    }

    public void exit() {
        calls += 5;
    }

    public void GPUInfo() {
        calls += 7;
    }

    public void renderWithReturns() {
        if (branch == 0) {
            calls += 1;
            return;
        }
        calls += 2;
    }

    public void renderWithHandler() {
        try {
            calls += 1;
            return;
        } catch (Throwable t) {
            calls += 1000;
        }
    }

    @SuppressWarnings("DoNotCallSuggester") // fixture: exercised via reflection to test thrown-exit hooks
    public void explode() {
        throw new IllegalStateException("boom");
    }

    public static void statik() {}

    public static void statik(int amount) {
        staticCalls += amount;
    }
}
