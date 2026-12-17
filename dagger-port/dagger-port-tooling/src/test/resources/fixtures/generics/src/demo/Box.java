package demo;

import javax.inject.Inject;
import other.Handle;

/**
 * Generic and not wired into any component: its factory exists but nothing calls it — the nexios
 * shape ({@code RpcEntity2Change_Factory}). The type parameter's bound lives in another package,
 * so the bound's import is part of the fixture's contract.
 */
public class Box<T extends Handle> {

    private final Widget widget;

    @Inject
    public Box(Widget widget) {
        this.widget = widget;
    }

    public Widget widget() {
        return widget;
    }
}