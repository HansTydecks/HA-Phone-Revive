from homeassistant.components import conversation


async def async_setup_entry(hass, entry, async_add_entities):
    async_add_entities([FakeAgent(entry)])


class FakeAgent(conversation.ConversationEntity):
    _attr_has_entity_name = True
    _attr_name = "Test-Agent"

    @property
    def supported_languages(self):
        return "*"

    def __init__(self, entry):
        self._attr_unique_id = entry.entry_id

    async def _async_handle_message(self, user_input, chat_log):
        text = "Welches Licht meinst du?" if "Frag" in user_input.text else "Alles klar."
        chat_log.async_add_assistant_content_without_tools(
            conversation.AssistantContent(agent_id=self.entity_id, content=text))
        return conversation.async_get_result_from_chat_log(user_input, chat_log)
