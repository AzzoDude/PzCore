package zombie.fixture;

import com.pzcore.agent.InjectedCallBenchmark;

public final class BenchTarget implements InjectedCallBenchmark.Call {
    public int value;

    @Override
    public void render() {
        value++;
    }

    @Override
    public int value() {
        return value;
    }
}
