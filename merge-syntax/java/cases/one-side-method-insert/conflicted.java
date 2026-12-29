package com.example.sample;

public class SampleService {

	private Roles roles;

		public boolean canForward() {
			return roles.has(RIGHT_FORWARD_ORDINAL);
		}

<<<<<<< HEAD
=======
		public boolean canPong() {
			return roles.has(RIGHT_PONG_ORDINAL);
		}
		
>>>>>>> DEV
		public boolean canPing() {
			return roles.has(RIGHT_PING_ORDINAL);
		}
}