package com.pzcore.stub.fixture;

import java.util.List;

public final class ApiRoot {
    public ApiMiddle middle;
    public String name;
    public List<ApiExternal> externals;
    public ApiMissing missing;

    public void fail() throws ApiException {}
}
