package demo;

import dagger.Component;

@Component(dependencies = Object.class)
public interface RefusedComponent {

	Widget widget();
}