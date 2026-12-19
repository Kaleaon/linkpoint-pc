// SessionShellController.h — Stage 1 interactive shell controller for
// LinkpointWinUI (grid selection, login with MFA, network recovery,
// local chat, IM conversations, and friends presence).
//
// Pure C++20 with zero WinRT dependency so it is exercised directly by
// PolicyTests.exe under MSVC and g++ as well as owned by MainWindow.
#pragma once

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <map>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "BackgroundSessionPolicy.h"
#include "LocalizationCatalogPolicy.h"
#include "LoginMfaPolicy.h"
#include "NativeBaseBridge.h"
#include "NetworkRecoveryPolicy.h"
#include "StateMigrationStore.h"

namespace linkpoint::shell {

struct GridOption {
    std::string id;
    std::string displayName;
    std::string loginUri;
    bool isCustom = false;
};

struct ImConversation {
    std::string peerId;
    std::string peerName;
    std::vector<native_bridge::InstantMessageEvent> messages;
};

class SessionShellController {
  public:
    SessionShellController() {
        grids_ = {
            {"secondlife", "Second Life (Agni)",
             "https://login.agni.lindenlab.com/cgi-bin/login.cgi", false},
            {"secondlife_beta", "Second Life Beta (Aditi)",
             "https://login.aditi.lindenlab.com/cgi-bin/login.cgi", false},
            {"osgrid", "OSGrid", "http://login.osgrid.org/", false},
            {"custom", "Custom OpenSim Grid", "", true},
        };
    }

    native_bridge::NativeBaseBridge& bridge() { return bridge_; }
    const native_bridge::NativeBaseBridge& bridge() const { return bridge_; }

    const std::vector<GridOption>& grids() const { return grids_; }
    std::size_t selectedGridIndex() const { return selectedGridIndex_; }

    void selectGrid(std::size_t index) {
        if (index >= grids_.size()) {
            return;
        }
        selectedGridIndex_ = index;
        mfaUiState_ = login_mfa::onAccountOrGridChange(mfaUiState_, false);
    }

    void setCustomGridUri(const std::string& uri) {
        customGridUri_ = uri;
        for (auto& g : grids_) {
            if (g.isCustom) {
                g.loginUri = uri;
            }
        }
    }

    std::string activeGridUri() const {
        if (selectedGridIndex_ < grids_.size()) {
            return grids_[selectedGridIndex_].isCustom ? customGridUri_
                                                       : grids_[selectedGridIndex_].loginUri;
        }
        return {};
    }

    std::string activeGridName() const {
        if (selectedGridIndex_ < grids_.size()) {
            return grids_[selectedGridIndex_].displayName;
        }
        return {};
    }

    void setAvatarName(const std::string& name) {
        avatarName_ = name;
        mfaUiState_ = login_mfa::onAccountOrGridChange(mfaUiState_, false);
    }

    const std::string& avatarName() const { return avatarName_; }

    // Apply persisted properties migrated from app/ or previous WinUI launch.
    void applyMigratedState(const state_migration::PropertiesState& props) {
        persistedState_ = props;
        if (auto name = props.get(state_migration::kAvatarNameKey)) {
            avatarName_ = *name;
        }
        if (auto hash = props.get(state_migration::kMfaHashKey)) {
            storedMfaHash_ = native_bridge::utf8ToU16(*hash);
        }
        if (auto uri = props.get(state_migration::kGridUriKey)) {
            bool matched = false;
            for (std::size_t i = 0; i < grids_.size(); ++i) {
                if (!grids_[i].isCustom && grids_[i].loginUri == *uri) {
                    selectedGridIndex_ = i;
                    matched = true;
                    break;
                }
            }
            if (!matched && !uri->empty()) {
                setCustomGridUri(*uri);
                selectedGridIndex_ = grids_.size() - 1;
            }
        }
    }

    state_migration::PropertiesState buildPersistableState() const {
        state_migration::PropertiesState out = persistedState_;
        out.set(state_migration::kStateSchemaVersionKey,
                state_migration::kStateSchemaVersionValue);
        out.set(state_migration::kAvatarNameKey, avatarName_);
        out.set(state_migration::kGridNameKey, activeGridName());
        out.set(state_migration::kGridUriKey, activeGridUri());
        if (storedMfaHash_.has_value()) {
            out.set(state_migration::kMfaHashKey, native_bridge::u16ToUtf8(*storedMfaHash_));
        }
        return out;
    }

    // Connection & root surface state driven by NetworkRecoveryPolicy.h.
    network_recovery::ConnectionState connectionState() const { return connectionState_; }
    network_recovery::RootSurface rootSurface() const {
        return network_recovery::rootSurface(connectionState_);
    }
    bool isMfaFieldVisible() const { return mfaRequired_; }
    const std::string& activeRegionName() const { return activeRegionName_; }
    const std::u16string& lastErrorReason() const { return lastErrorReason_; }

    // Sanitize user-typed MFA input per LoginMfaPolicy.h.
    std::u16string sanitizeMfaInput(const std::u16string& raw) const {
        return login_mfa::sanitizeMfaToken(raw);
    }

    bool canSubmitLogin(const std::string& password,
                        const std::u16string& mfaInput,
                        bool tosAccepted = true) const {
        login_mfa::SubmitInputs inputs;
        inputs.name = native_bridge::utf8ToU16(avatarName_);
        inputs.password = native_bridge::utf8ToU16(password);
        inputs.tosAccepted = tosAccepted;
        inputs.phase = mfaRequired_ ? login_mfa::LoginPhase::NeedsMfa
                                    : login_mfa::LoginPhase::Idle;
        inputs.mfaInput = mfaInput;
        return !activeGridUri().empty() && login_mfa::canSubmit(inputs);
    }

    native_bridge::LoginOutcome submitLogin(const std::string& password,
                                            const std::u16string& rawMfaToken,
                                            const std::string& startLocation = "last",
                                            bool rememberMfaDevice = true) {
        connectionState_ = network_recovery::ConnectionState::Connecting;
        lastErrorReason_.clear();

        native_bridge::LoginRequest req;
        req.gridName = activeGridName();
        req.gridUri = activeGridUri();
        req.username = avatarName_;
        req.password = password;
        req.rawMfaToken = rawMfaToken;
        req.storedMfaHash = storedMfaHash_;
        req.startLocation = startLocation;
        req.rememberMfaDevice = rememberMfaDevice;

        const auto outcome = bridge_.login(req);
        if (outcome.succeeded) {
            connectionState_ = network_recovery::ConnectionState::Connected;
            activeRegionName_ = outcome.regionName;
            mfaRequired_ = false;
            if (outcome.updatedMfaHash.has_value()) {
                storedMfaHash_ = outcome.updatedMfaHash;
            }
            return outcome;
        }

        connectionState_ = network_recovery::ConnectionState::Disconnected;
        lastErrorReason_ = outcome.resolvedReason;
        mfaRequired_ = outcome.needsMfaChallenge;
        return outcome;
    }

    void cancelConnecting() {
        if (connectionState_ == network_recovery::ConnectionState::Connecting ||
            connectionState_ == network_recovery::ConnectionState::Reconnecting) {
            connectionState_ = network_recovery::ConnectionState::Disconnected;
        }
    }

    void disconnect() {
        bridge_.logout();
        connectionState_ = network_recovery::ConnectionState::Disconnected;
        activeRegionName_.clear();
    }

    // Network adapter snapshot callback wired to NetworkRecoveryPolicy.h.
    void onNetworkSnapshot(std::optional<std::int64_t> adapterHandle, bool online) {
        connectivityTracker_.onSnapshot(adapterHandle, online);
        if (!online && connectionState_ == network_recovery::ConnectionState::Connected) {
            connectionState_ = network_recovery::ConnectionState::Reconnecting;
        } else if (online && connectionState_ == network_recovery::ConnectionState::Reconnecting) {
            bridge_.onNetworkHandover(true);
            connectionState_ = network_recovery::ConnectionState::Connected;
        }
    }

    std::int64_t networkGeneration() const { return connectivityTracker_.monitor.generation; }

    // Window minimize / close policy wired to BackgroundSessionPolicy.h.
    background_session::CloseAction onWindowCloseRequested() const {
        const bool wantsConnected =
            connectionState_ == network_recovery::ConnectionState::Connected ||
            connectionState_ == network_recovery::ConnectionState::Reconnecting;
        return background_session::closeWindowAction(backgroundPrefs_, wantsConnected);
    }

    void setBackgroundPrefs(const background_session::Prefs& prefs) {
        backgroundPrefs_ = prefs;
    }

    // Local chat surface.
    bool sendLocalChat(const std::string& text, std::int32_t channel = 0) {
        if (text.empty()) {
            return false;
        }
        const bool sent = bridge_.sendLocalChat(channel, text);
        if (sent) {
            localChat_.push_back(native_bridge::ChatMessageEvent{
                avatarName_.empty() ? "Me" : avatarName_, text, channel, false});
        }
        return sent;
    }

    void appendLocalChat(const native_bridge::ChatMessageEvent& event) {
        localChat_.push_back(event);
    }

    const std::vector<native_bridge::ChatMessageEvent>& localChat() const {
        return localChat_;
    }

    // IM conversations surface.
    bool sendInstantMessage(const std::string& peerId,
                            const std::string& peerName,
                            const std::string& text) {
        if (peerId.empty() || text.empty()) {
            return false;
        }
        const bool sent = bridge_.sendInstantMessage(peerId, text);
        if (sent) {
            auto& thread = imConversations_[peerId];
            thread.peerId = peerId;
            thread.peerName = peerName.empty() ? peerId : peerName;
            thread.messages.push_back(
                native_bridge::InstantMessageEvent{peerId, thread.peerName, text, true});
            activeImPeerId_ = peerId;
        }
        return sent;
    }

    void receiveInstantMessage(const native_bridge::InstantMessageEvent& event) {
        auto& thread = imConversations_[event.peerId];
        thread.peerId = event.peerId;
        thread.peerName = event.peerName.empty() ? event.peerId : event.peerName;
        thread.messages.push_back(event);
        if (activeImPeerId_.empty()) {
            activeImPeerId_ = event.peerId;
        }
    }

    const std::map<std::string, ImConversation>& imConversations() const {
        return imConversations_;
    }

    const std::string& activeImPeerId() const { return activeImPeerId_; }
    void setActiveImPeerId(const std::string& peerId) { activeImPeerId_ = peerId; }

    // Friends presence surface.
    void upsertFriend(const native_bridge::FriendPresenceEntry& entry) {
        for (auto& existing : friends_) {
            if (existing.avatarId == entry.avatarId) {
                existing = entry;
                return;
            }
        }
        friends_.push_back(entry);
    }

    std::vector<native_bridge::FriendPresenceEntry> filteredFriends(
        const std::string& query) const {
        if (query.empty()) {
            return friends_;
        }
        std::string lowerQuery = query;
        std::transform(lowerQuery.begin(), lowerQuery.end(), lowerQuery.begin(),
                       [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
        std::vector<native_bridge::FriendPresenceEntry> out;
        for (const auto& f : friends_) {
            std::string lowerName = f.displayName;
            std::transform(lowerName.begin(), lowerName.end(), lowerName.begin(),
                           [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
            if (lowerName.find(lowerQuery) != std::string::npos) {
                out.push_back(f);
            }
        }
        return out;
    }

    // CLDR plural category helper delegating to LocalizationCatalogPolicy.h.
    static std::string_view selectPluralKeySuffix(std::string_view locale, int count) {
        const auto cat = localization_catalog::selectPluralCategory(locale, count);
        return localization_catalog::pluralCategoryName(cat);
    }

  private:
    native_bridge::NativeBaseBridge bridge_;
    std::vector<GridOption> grids_;
    std::size_t selectedGridIndex_ = 0;
    std::string customGridUri_;
    std::string avatarName_;
    std::optional<std::u16string> storedMfaHash_;
    state_migration::PropertiesState persistedState_;

    network_recovery::ConnectionState connectionState_ =
        network_recovery::ConnectionState::Disconnected;
    network_recovery::ConnectivityTracker connectivityTracker_;
    login_mfa::MfaUiState mfaUiState_;
    background_session::Prefs backgroundPrefs_;
    bool mfaRequired_ = false;
    std::string activeRegionName_;
    std::u16string lastErrorReason_;

    std::vector<native_bridge::ChatMessageEvent> localChat_;
    std::map<std::string, ImConversation> imConversations_;
    std::string activeImPeerId_;
    std::vector<native_bridge::FriendPresenceEntry> friends_;
};

// Self-test exercising Stage 1 shell workflows and policy integration.
inline int runSessionShellControllerSelfTest() {
    int failures = 0;
    auto check = [&](bool cond) {
        if (!cond) ++failures;
    };

    SessionShellController ctrl;
    check(ctrl.rootSurface() == network_recovery::RootSurface::Login);
    check(ctrl.grids().size() >= 4);

    // Custom grid URI selection.
    ctrl.selectGrid(3);
    ctrl.setCustomGridUri("http://grid.example.org:8002/");
    check(ctrl.activeGridUri() == "http://grid.example.org:8002/");
    ctrl.selectGrid(0);
    ctrl.setAvatarName("Ruth Resident");
    check(ctrl.canSubmitLogin("secret", u""));

    // Bind mock native C-ABI table.
    native_bridge::BaseCAbiTable mock{};
    mock.abiVersion = []() -> std::uint32_t {
        return native_bridge::kLinkpointBaseAbiVersion;
    };
    mock.login = [](const char*, const char*, const char*, const char*, const char*,
                    const char*, char*, std::size_t, char*, std::size_t,
                    char* outHash, std::size_t hashCap,
                    char* outRegion, std::size_t regionCap) -> std::int32_t {
        const std::string h = "mfa-hash-99";
        const std::string r = "Sandbox Island";
        if (hashCap > h.size()) std::copy(h.begin(), h.end(), outHash);
        if (regionCap > r.size()) std::copy(r.begin(), r.end(), outRegion);
        return 0;
    };
    mock.logout = []() -> std::int32_t { return 0; };
    mock.sendLocalChat = [](std::int32_t, const char*) -> std::int32_t { return 0; };
    mock.sendIm = [](const char*, const char*) -> std::int32_t { return 0; };
    mock.pollEvents = [](char*, std::size_t) -> std::int32_t { return 0; };

    check(ctrl.bridge().bindTable(mock));

    // Login succeeds -> Main surface mounted.
    const auto outcome = ctrl.submitLogin("secret", u"123-456");
    check(outcome.succeeded);
    check(ctrl.rootSurface() == network_recovery::RootSurface::Main);
    check(ctrl.activeRegionName() == "Sandbox Island");

    // Persistable state preserves mfaHash without passwords.
    const auto persisted = ctrl.buildPersistableState();
    check(persisted.get(state_migration::kMfaHashKey) ==
          std::optional<std::string>("mfa-hash-99"));
    check(!persisted.get("password").has_value());

    // Network handover transitions Connected -> Reconnecting -> Connected
    // while keeping RootSurface::Main mounted.
    ctrl.onNetworkSnapshot(100, true);
    ctrl.onNetworkSnapshot(100, false);
    check(ctrl.connectionState() == network_recovery::ConnectionState::Reconnecting);
    check(ctrl.rootSurface() == network_recovery::RootSurface::Main);
    ctrl.onNetworkSnapshot(200, true);
    check(ctrl.connectionState() == network_recovery::ConnectionState::Connected);
    check(ctrl.networkGeneration() >= 1);

    // Local chat, IM, and friends presence filtering.
    check(ctrl.sendLocalChat("Hello Ahern!"));
    check(ctrl.localChat().size() == 1);
    check(ctrl.sendInstantMessage("peer-42", "Alice Linden", "Hi Alice"));
    check(ctrl.imConversations().count("peer-42") == 1);

    ctrl.upsertFriend({"peer-42", "Alice Linden", true});
    ctrl.upsertFriend({"peer-99", "Bob Resident", false});
    check(ctrl.filteredFriends("alice").size() == 1);
    check(ctrl.filteredFriends("").size() == 2);

    // Localization plural selection.
    check(SessionShellController::selectPluralKeySuffix("en", 1) == "one");
    check(SessionShellController::selectPluralKeySuffix("en", 3) == "other");

    ctrl.disconnect();
    check(ctrl.rootSurface() == network_recovery::RootSurface::Login);
    return failures;
}

}  // namespace linkpoint::shell
