from homeassistant import config_entries


class FakeAgentFlow(config_entries.ConfigFlow, domain="fakeagent"):
    VERSION = 1

    async def async_step_user(self, user_input=None):
        return self.async_create_entry(title="Test-Agent", data={})
