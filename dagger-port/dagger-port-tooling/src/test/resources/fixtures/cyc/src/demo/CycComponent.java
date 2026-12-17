package demo;

import dagger.Component;

@Component(modules = CycModule.class)
public interface CycComponent {

	Alpha alpha();
}