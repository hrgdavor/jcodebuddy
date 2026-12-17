package demo;

import dagger.Component;

@Component(modules = CycMbModule.class)
public interface CycMbComponent {

	HandlerA handlerA();

	Tag tag();
}