package zombie.fixture;

public final class AgentTarget {
    public int calls;

    public void render() {
        calls++;
    }

    public void render(int amount) {
        calls += amount;
    }

    public static void statik() {}
}
