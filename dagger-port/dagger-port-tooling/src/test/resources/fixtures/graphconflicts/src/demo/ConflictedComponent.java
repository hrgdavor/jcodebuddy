package demo;

import dagger.Component;

@Component(modules = ConflictModule.class)
public interface ConflictedComponent {

	Widget widget();

	String missing();
}