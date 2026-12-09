package zombie.fixture;

public final class AgentTarget {
    public int calls;
    public int branch;

    public void render() {
        calls++;
    }

    public void render(int amount) {
        calls += amount;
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

    public static void statik() {}
}
