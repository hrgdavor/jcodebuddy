package demo;

import java.util.Set;

import javax.inject.Singleton;

import dagger.Component;

@Singleton
@Component(modules = DBModule.class)
public interface DBComponent {

	String join();

	Set<String> tags();

	Set<Greeting> greetings();

	Widget widget();
}